package subflow.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import subflow.translation.SubtitleTranslator
import subflow.translation.TranslationEngine

class TranslationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app get() = application as SubFlowApplication
    private val notifications get() = getSystemService(NotificationManager::class.java)
    private var worker: Job? = null
    private var currentFile: Job? = null
    private var cancelFileId: String? = null

    override fun onCreate() {
        super.onCreate()
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, "Traducción de subtítulos", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == CANCEL_FILE) {
            val id = intent.getStringExtra(FILE_ID)
            val file = currentFile
            if (id != null && id == app.activeJob.value?.id && file?.isActive == true) {
                cancelFileId = id
                file.cancel()
            }
            if (worker == null) stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == PAUSE) {
            worker?.cancel()
            if (worker == null) stopSelf()
            return START_NOT_STICKY
        }
        if (worker?.isCompleted == false) return START_NOT_STICKY
        val ids = intent?.getStringArrayListExtra(IDS).orEmpty().distinct()
        if (ids.isEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION, notification("Preparando subtítulos", 0, 0))
        worker = scope.launch { process(ids) }
        return START_NOT_STICKY
    }

    private suspend fun process(ids: List<String>) {
        val repository = app.repository
        var activeId: String? = null
        var currentConfig: JobConfig? = null
        var engine: TranslationEngine? = null
        try {
            for ((index, id) in ids.withIndex()) {
                currentCoroutineContext().ensureActive()
                activeId = id
                val stored = repository.beginTranslation(id)
                if (stored == null) {
                    activeId = null
                    continue
                }
                val config = checkNotNull(stored.config)
                val active = ActiveJob(id, stored.name, index + 1, ids.size)
                app.activeJob.value = active
                try {
                    supervisorScope {
                        val file = async(start = CoroutineStart.LAZY) {
                            val subtitle = repository.document(stored)
                            val options = config.options()
                            if (engine == null || config != currentConfig) {
                                engine?.close()
                                engine = null
                                val next = app.engines.create(config.kind, config.model.trim(), config.wifiOnly, config.mlKitContext)
                                engine = next
                                currentConfig = null
                                app.activeJob.value = active.copy(preparingModel = true)
                                notifications.notify(NOTIFICATION, notification("Preparando ${stored.name}", 0, 0))
                                next.prepare(options) { fraction ->
                                    app.activeJob.value = active.copy(preparingModel = true, modelProgress = fraction)
                                    notifications.notify(NOTIFICATION, notification(
                                        "Preparando ${stored.name}", if (fraction == null) 0 else 100,
                                        ((fraction ?: 0f) * 100).toInt()
                                    ))
                                }
                                currentConfig = config
                            }
                            app.activeJob.value = active
                            val title = "${active.index}/${active.totalFiles} · ${stored.name}"
                            notifications.notify(NOTIFICATION, notification(title, stored.total, stored.replacements.size))
                            val translations = SubtitleTranslator().translate(
                                subtitle, checkNotNull(engine), options, stored.replacements
                            ) { added, progress ->
                                withContext(NonCancellable) {
                                    repository.update(id) { it.copy(replacements = it.replacements + added) }
                                }
                                notifications.notify(NOTIFICATION, notification(title, progress.total, progress.completed))
                            }
                            repository.update(id) { it.copy(replacements = translations, status = JobStatus.DONE) }
                        }
                        currentFile = file
                        try {
                            file.await()
                        } finally {
                            currentFile = null
                        }
                    }
                    activeId = null
                } catch (cancelled: CancellationException) {
                    if (cancelFileId != id) throw cancelled
                    cancelFileId = null
                    withContext(NonCancellable) { repository.removeCancelled(id) }
                    if (currentConfig == null) {
                        engine?.close()
                        engine = null
                    }
                    activeId = null
                } catch (failure: Exception) {
                    if (currentConfig == null) {
                        engine?.close()
                        engine = null
                    }
                    repository.update(id) { it.copy(
                        status = JobStatus.FAILED,
                        error = failure.message ?: "No se pudo traducir el archivo"
                    ) }
                    activeId = null
                }
            }
        } finally {
            try {
                val pausedId = activeId
                if (pausedId != null) withContext(NonCancellable) {
                    if (repository.get(pausedId)?.status == JobStatus.TRANSLATING) {
                        repository.update(pausedId) { it.copy(status = JobStatus.PAUSED) }
                    }
                }
            } finally {
                try {
                    engine?.close()
                } finally {
                    app.activeJob.value = null
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        worker?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(title: String, total: Int, completed: Int): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val pause = PendingIntent.getService(this, 1, Intent(this, TranslationService::class.java).setAction(PAUSE),
            PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_subflow)
            .setContentTitle(title)
            .setContentText(if (total > 0) "$completed de $total" else "SubFlow")
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(total, completed, total == 0)
            .addAction(Notification.Action.Builder(null, "Pausar", pause).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "subtitles"
        private const val NOTIFICATION = 202
        private const val IDS = "job_ids"
        private const val PAUSE = "subflow.PAUSE"
        private const val CANCEL_FILE = "subflow.CANCEL_FILE"
        private const val FILE_ID = "file_id"

        internal fun start(context: Context, ids: List<String>) {
            if (ids.isEmpty()) return
            val intent = Intent(context, TranslationService::class.java).putStringArrayListExtra(IDS, ArrayList(ids))
            ContextCompat.startForegroundService(context, intent)
        }

        internal fun pause(context: Context) {
            context.startService(Intent(context, TranslationService::class.java).setAction(PAUSE))
        }

        internal fun cancelFile(context: Context, id: String) {
            context.startService(Intent(context, TranslationService::class.java)
                .setAction(CANCEL_FILE).putExtra(FILE_ID, id))
        }
    }
}
