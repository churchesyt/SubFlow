package subflow.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.util.AtomicFile
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import subflow.subtitle.SubtitleParser
import subflow.translation.SubtitleTranslator
import subflow.translation.android.EngineKind
import subflow.translation.android.MlKitEngine

internal class AnimeFollowWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val app = context.applicationContext as SubFlowApplication
    private val notifier = app.getSystemService(NotificationManager::class.java)
    private val network = app.getSystemService(ConnectivityManager::class.java)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val rule = app.follows.rules.value[inputData.getInt("anime", -1)] ?: return@withContext Result.success()
        if (rule.wifiOnly && network.getNetworkCapabilities(network.activeNetwork)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) return@withContext Result.success()
        try {
            val episodes = AniListCalendar().episodes(rule.animeId, rule.since)
                .filter { it.airingAt <= Instant.now().epochSecond }
            val sources = app.providers.enabled().mapNotNull { app.providers.create(it, app.providers.base()) }
            if (sources.isEmpty()) throw IOException("Activa un proveedor disponible en SubFlow")
            for (episode in episodes.distinctBy { it.episode }) {
                process(rule, episode.episode, sources)
            }
            app.follows.markFailure(rule, null)
            Result.success()
        } catch (timedOut: TimeoutCancellationException) {
            reportFailure(rule, "Se agotó el tiempo de espera")
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            reportFailure(rule, providerError(failure))
            Result.success()
        }
    }

    private suspend fun process(rule: AnimeFollowRule, number: Int, sources: List<SubtitleProvider>) {
        val id = "follow-" + rule.animeId + "-" + number
        val saved = app.calendarLibrary.entries.value.firstOrNull { it.id == id }
        if (saved?.automaticState == "Listo" || saved?.automaticState == "Disponible" && !rule.automaticChoice) return
        var entry = saved ?: CalendarLibraryEntry(id, rule.title, null, rule.language, number)
        val query = EpisodeQuery(rule.searchTitle, rule.season, number + rule.episodeOffset, allLanguages = true)
        val folder by lazy { FollowFolder(app.contentResolver, Uri.parse(rule.folder)) }
        try {
            val original = if (entry.uri != null && entry.name != null) {
                DownloadedSubtitle(checkNotNull(entry.name), folder.read(Uri.parse(entry.uri)))
            } else {
                val results = SubtitleSearch().search(sources, query)
                val hit = selectFollowHit(results.hits, rule)
                if (hit == null) {
                    if (results.errors.isNotEmpty()) throw IOException(results.errors.values.joinToString("; "))
                    app.calendarLibrary.save(entry.copy(error = null, automaticState = "Pendiente"))
                    return
                }
                entry = entry.copy(release = hit.release, provider = hit.provider, language = hit.language, error = null)
                if (!rule.automaticChoice) {
                    app.calendarLibrary.save(entry.copy(automaticState = "Disponible"))
                    notify(rule.animeId, rule.title, "Ya hay subtítulos para el episodio " + number)
                    return
                }
                val provider = sources.first { it.provider == hit.provider }
                val downloaded = withTimeout(55_000) { provider.download(hit, query) }
                val uri = folder.save(rule, downloaded)
                entry = entry.copy(name = downloaded.name, uri = uri.toString(), automaticState = "Descargado")
                app.calendarLibrary.save(entry)
                downloaded
            }
            if (rule.translate && entry.language.substringBefore('-') != "es") {
                setForeground(ForegroundInfo(-rule.animeId, notification(rule.title, "Traduciendo episodio " + number),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC))
                app.calendarLibrary.save(entry.copy(error = null, automaticState = "Traduciendo"))
                val translated = translate(rule, entry, original)
                val uri = folder.save(rule, translated)
                entry = entry.copy(translatedUri = uri.toString())
            }
            app.calendarLibrary.save(entry.copy(error = null, automaticState = "Listo"))
            checkpoint(id).delete()
            notify(rule.animeId, rule.title, "Subtítulo listo para el episodio " + number)
        } catch (timedOut: TimeoutCancellationException) {
            storeFailure(rule, entry, "Se agotó el tiempo de espera")
        } catch (cancelled: CancellationException) {
            app.calendarLibrary.save(entry.copy(automaticState = if (entry.uri != null) "Descargado" else "Pendiente"))
            throw cancelled
        } catch (failure: Exception) {
            storeFailure(rule, entry, providerError(failure))
        }
    }

    private suspend fun translate(rule: AnimeFollowRule, entry: CalendarLibraryEntry, file: DownloadedSubtitle): DownloadedSubtitle {
        val doc = SubtitleParser.parse(file.bytes, file.name)
        val localReady = rule.localFallback && rule.translation.kind.cloud && MlKitEngine.spanishModelAvailable()
        val config = rule.translation.copy(language = entry.language, wifiOnly = rule.wifiOnly,
            fallbackEngine = if (localReady) EngineKind.ML_KIT.name else "")
        val options = config.options()
        val checkpoint = checkpoint(entry.id)
        val fragments = try {
            Json.decodeFromString<Map<Int, String>>(checkpoint.readFully().decodeToString()).toMutableMap()
        } catch (_: FileNotFoundException) {
            mutableMapOf()
        }
        val engine = config.createEngine(app.engines)
        try {
            engine.prepare(options) {}
            val replacements = SubtitleTranslator().translate(doc, engine, options, completed = fragments) { added, _ ->
                fragments.putAll(added)
                val pending = checkpoint.startWrite()
                try {
                    pending.write(Json.encodeToString(fragments).encodeToByteArray())
                    checkpoint.finishWrite(pending)
                } catch (failure: Exception) {
                    checkpoint.failWrite(pending)
                    throw failure
                }
            }
            val name = file.name.substringBeforeLast('.').substringBeforeLast('.') + ".es." + doc.format.extension
            return DownloadedSubtitle(name, doc.write(replacements))
        } finally {
            engine.close()
        }
    }

    private fun checkpoint(id: String): AtomicFile {
        val dir = File(app.noBackupFilesDir, "follow-checkpoints")
        check(dir.mkdirs() || dir.isDirectory)
        return AtomicFile(File(dir, id + ".json"))
    }

    private fun storeFailure(rule: AnimeFollowRule, entry: CalendarLibraryEntry, message: String) {
        app.calendarLibrary.save(entry.copy(error = message, automaticState = "Pendiente"))
        if (entry.error != message) notify(rule.animeId, rule.title, message)
    }

    private fun reportFailure(rule: AnimeFollowRule, message: String) {
        if (app.follows.markFailure(rule, message)) notify(rule.animeId, rule.title, message)
    }

    private fun notify(id: Int, title: String, message: String) {
        if (Build.VERSION.SDK_INT < 33 ||
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            notifier.notify(id, notification(title, message))
        }
    }

    private fun notification(title: String, message: String): Notification {
        val channel = "anime-follow"
        notifier.createNotificationChannel(NotificationChannel(channel, "Seguimiento de anime", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(app, channel)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(message)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
    }
}
