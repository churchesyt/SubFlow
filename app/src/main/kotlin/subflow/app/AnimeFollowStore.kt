package subflow.app

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class AnimeFollowRule(
    val animeId: Int,
    val title: String,
    val searchTitle: String,
    val folder: String,
    val season: Int = 1,
    val episodeOffset: Int = 0,
    val release: String = "",
    val language: String = "es",
    val wifiOnly: Boolean = true,
    val intervalMinutes: Long = 60,
    val automaticChoice: Boolean = true,
    val translate: Boolean = false,
    val localFallback: Boolean = false,
    val translation: JobConfig = JobConfig(),
    val since: Long = Instant.now().epochSecond,
    val lastFailure: String? = null
)

internal class AnimeFollowStore(private val context: Context) {
    private val preferences = context.getSharedPreferences("anime_follows", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(runCatching {
        Json.decodeFromString<Map<Int, AnimeFollowRule>>(preferences.getString("rules", "{}") ?: "{}")
    }.getOrDefault(emptyMap()))
    val rules = mutable.asStateFlow()

    @Synchronized
    fun save(rule: AnimeFollowRule) {
        persist(mutable.value + (rule.animeId to rule))
        val request = PeriodicWorkRequestBuilder<AnimeFollowWorker>(rule.intervalMinutes, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(
                if (rule.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            ).build())
            .setInputData(workDataOf("anime" to rule.animeId))
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            "anime-follow-" + rule.animeId, ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE, request
        )
    }

    @Synchronized
    fun stop(id: Int) {
        persist(mutable.value - id)
        WorkManager.getInstance(context).cancelUniqueWork("anime-follow-" + id)
    }

    @Synchronized
    fun markFailure(rule: AnimeFollowRule, message: String?): Boolean {
        val current = mutable.value[rule.animeId] ?: return false
        if (current.copy(lastFailure = rule.lastFailure) != rule || current.lastFailure == message) return false
        persist(mutable.value + (rule.animeId to current.copy(lastFailure = message)))
        return true
    }

    private fun persist(rules: Map<Int, AnimeFollowRule>) {
        preferences.edit().putString("rules", Json.encodeToString(rules)).apply()
        mutable.value = rules
    }
}

internal fun selectFollowHit(hits: List<SubtitleHit>, rule: AnimeFollowRule): SubtitleHit? {
    val preferred = rule.language.substringBefore('-')
    val ranked = hits.filter { it.unavailable == null && !it.forced && !it.signs }
        .filter {
            val language = it.language.substringBefore('-')
            if (rule.translate) language == "es" || language == "en" else language == preferred
        }
        .sortedWith(compareBy<SubtitleHit> {
            val language = it.language.substringBefore('-')
            when {
                rule.translate && language == "es" && it.language == rule.language -> 0
                rule.translate && language == "es" -> 1
                it.language == rule.language -> 2
                else -> 3
            }
        }.thenByDescending {
            rule.release.isNotBlank() && titleMatches(it.release, rule.release)
        }.thenBy { it.provider.ordinal }
            .thenByDescending { it.score != null }
            .thenByDescending { it.score ?: 0.0 }
            .thenByDescending { it.downloads ?: it.seeders ?: 0L })
    return ranked.firstOrNull()
}
