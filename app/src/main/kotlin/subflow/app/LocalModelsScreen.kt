package subflow.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun LocalModelsScreen(model: MainViewModel) {
    val installed by model.installedModels.collectAsStateWithLifecycle()
    val download by model.modelDownload.collectAsStateWithLifecycle()
    val busy by model.busy.collectAsStateWithLifecycle()
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    LazyColumn(
        modifier = Modifier.widthIn(max = 800.dp).fillMaxWidth(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Modelos de revisión · Descarga opcional", style = MaterialTheme.typography.titleMedium)
            Text(
                if (model.localModelsSupported) "Descarga un modelo y úsalo desde el editor de la traducción."
                else "La revisión local requiere Android ARM de 64 bits.",
                style = MaterialTheme.typography.bodyMedium
            )
        }
        items(LocalModel.entries, key = { it.name }) { entry ->
            OutlinedCard {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(entry.title, style = MaterialTheme.typography.titleMedium)
                        Text(entry.displaySize, style = MaterialTheme.typography.labelLarge)
                    }
                    val current = download
                    when {
                        current?.model == entry -> {
                            LinearProgressIndicator(progress = { current.progress }, modifier = Modifier.fillMaxWidth())
                            Text("Descargando ${(current.progress * 100).toInt()} %")
                            TextButton(onClick = model::cancelModelDownload) { Text("Cancelar descarga") }
                        }
                        entry in installed -> {
                            Text("Disponible sin conexión", style = MaterialTheme.typography.bodySmall)
                            TextButton(enabled = !busy && current == null, onClick = { deleting = entry.name }) {
                                Text("Eliminar modelo", color = MaterialTheme.colorScheme.error)
                            }
                        }
                        else -> Button(
                            enabled = model.localModelsSupported && !busy && current == null,
                            onClick = { model.downloadModel(entry) }
                        ) { Text("Descargar") }
                    }
                }
            }
        }
    }
    LocalModel.entries.firstOrNull { it.name == deleting }?.let { entry ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("¿Eliminar ${entry.title}?") },
            text = { Text("Se liberarán ${entry.displaySize} de almacenamiento. Tus traducciones guardadas se conservan.") },
            confirmButton = {
                TextButton(enabled = download == null && !busy, onClick = {
                    deleting = null
                    model.deleteModel(entry)
                }) { Text("Eliminar", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancelar") } }
        )
    }
}
