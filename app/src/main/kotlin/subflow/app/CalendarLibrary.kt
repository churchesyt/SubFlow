package subflow.app

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class CalendarLibraryEntry(
    val id: String,
    val release: String,
    val provider: Provider?,
    val language: String,
    val episode: Int,
    val name: String? = null,
    val uri: String? = null,
    val jobId: String? = null,
    val error: String? = null,
    val translatedUri: String? = null,
    val automaticState: String? = null
) {
    fun status(job: SubtitleJob?): String = when {
        error != null || job?.status == JobStatus.FAILED -> "Error"
        automaticState != null -> automaticState
        job?.status == JobStatus.DONE -> "Listo"
        job?.status == JobStatus.TRANSLATING -> "Traduciendo"
        job != null -> "Pendiente"
        uri != null -> "Descargado"
        else -> "Pendiente"
    }
}

internal class CalendarLibrary(context: Context) {
    private val preferences = context.getSharedPreferences("calendar_library", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(
        runCatching { Json.decodeFromString<List<CalendarLibraryEntry>>(preferences.getString("entries", "[]") ?: "[]") }
            .getOrDefault(emptyList())
    )
    val entries = mutable.asStateFlow()

    @Synchronized
    fun save(entry: CalendarLibraryEntry) {
        val updated = listOf(entry) + mutable.value.filterNot { it.id == entry.id }
        preferences.edit().putString("entries", Json.encodeToString(updated)).apply()
        mutable.value = updated
    }
}
