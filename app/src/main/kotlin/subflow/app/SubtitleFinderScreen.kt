package subflow.app

import android.content.ClipData
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.util.Locale

@Composable
internal fun SubtitleFinderScreen(finder: SubtitleFinder, state: FinderState) {
    val context = LocalContext.current
    val create = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        finder.finishSave(it.data?.data, it.data?.flags ?: 0)
    }
    LaunchedEffect(state.launchSave) {
        if (state.launchSave) state.pendingSave?.let { file ->
            finder.edit { it.copy(launchSave = false) }
            runCatching {
                create.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(exportMime(file.name)).putExtra(Intent.EXTRA_TITLE, file.name))
            }.onFailure { finder.finishSave(null) }
        }
    }
    LazyColumn(Modifier.widthIn(max = 800.dp).fillMaxWidth(), contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (state.settings) {
            items(Provider.entries) { provider ->
                OutlinedCard {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(provider in state.enabled, { finder.toggle(provider, it) }, enabled = !state.busy)
                            Text(provider.label, style = MaterialTheme.typography.titleMedium)
                        }
                        if (provider == Provider.TOSHO) {
                            var base by remember(state.base) { mutableStateOf(state.base) }
                            OutlinedTextField(base, { base = it }, label = { Text("Base HTTPS") }, singleLine = true,
                                modifier = Modifier.fillMaxWidth(), enabled = !state.busy)
                            TextButton(onClick = { finder.saveBase(base) }, enabled = !state.busy) { Text("Guardar base") }
                        } else if (provider == Provider.TSUKIHIME || provider == Provider.SUBTITLE_CAT) {
                            Text("Acceso público", style = MaterialTheme.typography.bodySmall)
                        } else {
                            var key by remember { mutableStateOf("") }
                            OutlinedTextField(key, { key = it }, label = {
                                Text(if (provider in state.keyed) "Reemplazar clave guardada" else "Clave de API")
                            }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(), enabled = !state.busy)
                            Row {
                                TextButton(enabled = key.isNotBlank() && !state.busy, onClick = {
                                    finder.saveKey(provider, key)
                                    key = ""
                                }) { Text("Guardar clave") }
                                if (provider in state.keyed) TextButton(enabled = !state.busy,
                                    onClick = { finder.saveKey(provider, null) }) { Text("Eliminar clave") }
                            }
                        }
                    }
                }
            }
        } else {
            item {
                if (state.calendarEpisode != null) {
                    Text("Episodio ${state.calendarEpisode} en AniList",
                        style = MaterialTheme.typography.titleMedium)
                    Text("Ajusta temporada y episodio si la edición usa otra numeración.",
                        style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(state.title, { value -> finder.edit { it.copy(title = value.take(180)) } },
                    label = { Text("Título de la serie") }, singleLine = true, enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(state.season, { value -> finder.edit { it.copy(season = value.filter(Char::isDigit).take(2)) } },
                        label = { Text("Temporada") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true, modifier = Modifier.weight(1f), enabled = !state.busy)
                    OutlinedTextField(state.episode, { value -> finder.edit { it.copy(episode = value.filter(Char::isDigit).take(4)) } },
                        label = { Text("Episodio") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true, modifier = Modifier.weight(1f), enabled = !state.busy)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = finder::find, enabled = !state.busy && state.title.isNotBlank() &&
                        state.episode.isNotBlank()) { Text("Buscar") }
                    Checkbox(state.includeSpecial, { flag -> finder.edit { it.copy(includeSpecial = flag) } })
                    Text("Incluir carteles y pistas forzadas")
                }
            }
        }
        if (state.busy) item {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            if (state.searching) TextButton(onClick = finder::stopSearch) { Text("Detener búsqueda") }
        }
        state.message?.let { message -> item { Text(message) } }
        if (!state.settings) {
            state.saved?.let { (uri, file) ->
                item {
                    OutlinedCard {
                        Column(Modifier.padding(12.dp)) {
                            Text(file.name)
                            Row {
                                TextButton(onClick = {
                                    val open = Intent(Intent.ACTION_VIEW).setDataAndType(uri, exportMime(file.name))
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    runCatching { context.startActivity(open) }.onFailure {
                                        finder.edit { it.copy(message = "No hay una app para abrir este formato") }
                                    }
                                }) { Text("Abrir") }
                                TextButton(onClick = {
                                    val send = Intent(Intent.ACTION_SEND).setType(exportMime(file.name))
                                        .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    send.clipData = ClipData.newRawUri(file.name, uri)
                                    context.startActivity(Intent.createChooser(send, file.name))
                                }) { Text("Compartir") }
                                if (file.name.substringBeforeLast('.').substringAfterLast('.').substringBefore('-') != "es") {
                                    TextButton(onClick = finder::translateSaved, enabled = !state.busy) { Text("Traducir") }
                                }
                            }
                        }
                    }
                }
            }
            state.results.errors.forEach { (provider, message) ->
                item { Text("${provider.label} · $message", color = MaterialTheme.colorScheme.error) }
            }
            state.query?.let { query ->
                item { Text("${query.title} · ${query.code}", style = MaterialTheme.typography.titleMedium) }
            }
            val hits = state.results.hits.filter { state.includeSpecial || !it.forced && !it.signs }
            if (state.searched && hits.isEmpty() && !state.busy) item { Text("Sin pistas visibles para este episodio") }
            items(hits, key = { it.resultKey }) { hit ->
                OutlinedCard {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(hit.release, style = MaterialTheme.typography.titleSmall)
                        val metadata = buildList {
                            add(Locale.forLanguageTag(hit.language).getDisplayLanguage(Locale.forLanguageTag("es"))
                                .takeUnless { it.isBlank() || hit.language == "und" } ?: "Idioma desconocido")
                            add(hit.provider.label)
                            if (hit.format.isNotBlank()) add(hit.format.uppercase(Locale.ROOT))
                            else add("Formato por confirmar")
                            add(when {
                                hit.signs -> "Carteles"
                                hit.forced -> "Forzada"
                                hit.hearingImpaired -> "SDH"
                                hit.default -> "Predeterminada"
                                else -> "Diálogo"
                            })
                            hit.score?.let { add("Puntuación ${String.format(Locale.getDefault(), "%.1f", it)}") }
                            hit.downloads?.let { add("$it descargas") }
                            hit.seeders?.let { add("$it semillas") }
                            hit.size?.let { add("${it / 1024} KiB") }
                        }
                        Text(if (hit.unavailable == null) metadata.joinToString(" · ") else
                            "${hit.provider.label} · ${hit.unavailable}", style = MaterialTheme.typography.bodySmall)
                        if (hit.unavailable == null) Row {
                            TextButton(onClick = { finder.download(hit, false) }, enabled = !state.busy) {
                                Text("Descargar")
                            }
                            if (!hit.spanish) TextButton(onClick = { finder.download(hit, true) }, enabled = !state.busy) {
                                Text("Traducir")
                            }
                        }
                        if (hit.unavailable == null && Build.VERSION.SDK_INT >= 29) TextButton(onClick = { finder.download(hit, false, true) },
                            enabled = !state.busy) { Text("Elegir ubicación") }
                    }
                }
            }
        }
    }
}
