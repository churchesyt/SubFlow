package subflow.app

import android.content.Context
import subflow.translation.android.GeminiKeyStore

internal class SubtitleProviderCatalog(context: Context) {
    val preferences = context.getSharedPreferences("subtitle_finder", Context.MODE_PRIVATE)
    val keys = listOf(Provider.OPEN, Provider.SUBDL).associateWith {
        GeminiKeyStore(context, "subtitle_finder_${it.name.lowercase()}_secrets")
    }
    private val http = Provider.entries.associateWith { SubtitleHttp() }

    fun enabled() = Provider.entries.filterTo(mutableSetOf()) {
        preferences.getBoolean(it.name, it == Provider.TOSHO || it == Provider.TSUKIHIME)
    }

    fun base() = runCatching { toshoBase(preferences.getString("tosho_base", null) ?: DEFAULT_TOSHO) }
        .getOrDefault(DEFAULT_TOSHO)

    fun create(provider: Provider, base: String, redirect: (String) -> Unit = {}): SubtitleProvider? {
        val client = http.getValue(provider)
        return when (provider) {
            Provider.TOSHO -> AnimeToshoProvider(base, redirect, client)
            Provider.TSUKIHIME -> TsukiHimeProvider(client)
            Provider.SUBTITLE_CAT -> SubtitleCatProvider(client)
            Provider.OPEN -> runCatching { keys.getValue(provider).read() }.getOrNull()?.let { OpenSubtitlesProvider(it, client) }
            Provider.SUBDL -> runCatching { keys.getValue(provider).read() }.getOrNull()?.let { SubDlProvider(it, client) }
        }
    }
}
