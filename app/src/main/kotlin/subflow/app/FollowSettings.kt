package subflow.app

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import subflow.translation.android.EngineKind

@Composable
internal fun FollowSettings(anime: CalendarAnime, config: JobConfig, existing: AnimeFollowRule?,
    close: () -> Unit, save: (AnimeFollowRule) -> Unit, stop: () -> Unit) {
    val context = LocalContext.current
    var rule by remember { mutableStateOf(existing ?: AnimeFollowRule(anime.id, anime.name, anime.name, "", translation = config)) }
    var season by remember { mutableStateOf(rule.season.toString()) }
    var offset by remember { mutableStateOf(rule.episodeOffset.toString()) }
    var folderError by remember { mutableStateOf(false) }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            folderError = runCatching {
                context.contentResolver.takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }.isFailure
            if (!folderError) rule = rule.copy(folder = uri.toString())
        }
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    AlertDialog(onDismissRequest = close, title = { Text("Seguimiento automático") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(anime.name, style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(rule.searchTitle, { rule = rule.copy(searchTitle = it.take(180)) },
                label = { Text("Título para buscar") }, singleLine = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(season, { season = it.take(2) }, Modifier.weight(1f),
                    label = { Text("Temporada") }, singleLine = true)
                OutlinedTextField(offset, { offset = it.take(5) }, Modifier.weight(1f),
                    label = { Text("Desfase de episodio") }, singleLine = true)
            }
            OutlinedTextField(rule.release, { rule = rule.copy(release = it.take(180)) },
                label = { Text("Release preferido (opcional)") }, singleLine = true)
            OutlinedTextField(rule.language, { rule = rule.copy(language = it.lowercase().take(16)) },
                label = { Text("Idioma preferido, p. ej. es-419") }, singleLine = true)
            FollowChoice("Revisar cada " + rule.intervalMinutes + " min",
                listOf(15L, 30L, 60L, 180L, 360L).map { it to "$it min" }) { rule = rule.copy(intervalMinutes = it) }
            FollowSwitch("Solo Wi-Fi", rule.wifiOnly) { rule = rule.copy(wifiOnly = it) }
            FollowSwitch("Elegir el mejor automáticamente", rule.automaticChoice) {
                rule = rule.copy(automaticChoice = it, translate = rule.translate && it)
            }
            if (rule.automaticChoice) {
                FollowSwitch("Traducir automáticamente al español", rule.translate) { rule = rule.copy(translate = it) }
                if (rule.translate) {
                    FollowChoice(rule.translation.kind.followLabel(), EngineKind.entries.map { it to it.followLabel() }) {
                        rule = rule.copy(translation = rule.translation.copy(engine = it.name))
                    }
                    if (rule.translation.kind.cloud) {
                        FollowSwitch("Usar ML Kit si falla la nube", rule.localFallback) { rule = rule.copy(localFallback = it) }
                    }
                }
                OutlinedButton(onClick = { folder.launch(null) }) {
                    Text(if (rule.folder.isBlank()) "Elegir carpeta" else "Cambiar carpeta")
                }
                if (folderError) Text("Android no concedió acceso a la carpeta.", color = MaterialTheme.colorScheme.error)
            }
            existing?.lastFailure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (existing != null) TextButton(onClick = { stop(); close() }) { Text("Dejar de seguir") }
        }
    }, confirmButton = {
        val selectedSeason = season.toIntOrNull()
        val selectedOffset = offset.toIntOrNull()
        val valid = selectedSeason in 0..99 && selectedOffset != null && rule.searchTitle.isNotBlank() &&
            (!rule.automaticChoice || rule.folder.isNotBlank()) && rule.language.matches(Regex("[a-z]{2,3}(?:-[a-z0-9]{2,8})*"))
        TextButton(enabled = valid, onClick = {
            save(rule.copy(season = checkNotNull(selectedSeason), episodeOffset = checkNotNull(selectedOffset)))
            if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            close()
        }) { Text("Guardar") }
    }, dismissButton = { TextButton(onClick = close) { Text("Cancelar") } })
}

@Composable
private fun FollowSwitch(label: String, checked: Boolean, toggle: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, toggle)
        Text(label)
    }
}

@Composable
private fun <T> FollowChoice(label: String, options: List<Pair<T, String>>, choose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text(label) }
        DropdownMenu(open, { open = false }) {
            options.forEach { (value, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = { choose(value); open = false })
            }
        }
    }
}

private fun EngineKind.followLabel(): String = when (this) {
    EngineKind.OPUS_CPU -> "Opus-MT CPU"
    EngineKind.OPUS_FAST -> "Opus-MT rápido"
    EngineKind.ML_KIT -> "ML Kit"
    EngineKind.GEMINI -> "Gemini"
    EngineKind.GROQ -> "Groq"
    else -> gemma?.label ?: name
}
