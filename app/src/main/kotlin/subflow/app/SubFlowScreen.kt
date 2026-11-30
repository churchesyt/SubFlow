package subflow.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.view.WindowCompat
import kotlinx.coroutines.launch
import subflow.subtitle.SubtitleCue
import subflow.translation.TranslationTone
import subflow.translation.android.EngineKind
import subflow.translation.android.MlKitEngine
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SubFlowScreen(model: MainViewModel) {
    val theme by model.theme.collectAsStateWithLifecycle()
    val config by model.config.collectAsStateWithLifecycle()
    val jobs by model.jobs.collectAsStateWithLifecycle()
    val selected by model.selected.collectAsStateWithLifecycle()
    val active by model.active.collectAsStateWithLifecycle()
    val busy by model.busy.collectAsStateWithLifecycle()
    val keyStored by model.keyStored.collectAsStateWithLifecycle()
    val preview by model.preview.collectAsStateWithLifecycle()
    val message by model.message.collectAsStateWithLifecycle()
    var history by rememberSaveable { mutableStateOf(false) }
    var modelsOpen by rememberSaveable { mutableStateOf(false) }
    var exporting by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    var cancelling by rememberSaveable { mutableStateOf<String?>(null) }
    val snack = remember { SnackbarHostState() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), model::import)
    val save = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val id = exporting
        exporting = null
        val uri = if (result.resultCode == Activity.RESULT_OK) result.data?.data else null
        if (uri != null && id != null) model.export(id, uri)
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) model.exportAll(uri)
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val context = LocalContext.current
    var askedNotifications by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(active != null) {
        if (active != null && Build.VERSION.SDK_INT >= 33 && !askedNotifications) {
            askedNotifications = true
            if (context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED) {
                notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
    fun saveJob(job: SubtitleJob) {
        exporting = job.id
        save.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(exportMime(job.outputName)).putExtra(Intent.EXTRA_TITLE, job.outputName))
    }
    LaunchedEffect(message) {
        val text = message ?: return@LaunchedEffect
        snack.showSnackbar(text)
        model.clearMessage(text)
    }
    val dark = when (theme) {
        ThemeMode.SYSTEM, ThemeMode.DYNAMIC -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val colors = subFlowColors(context, theme, dark)
    SideEffect {
        val window = (context as? Activity)?.window ?: return@SideEffect
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        bars.isAppearanceLightStatusBars = !dark
        bars.isAppearanceLightNavigationBars = !dark
    }
    val currentPreview = preview
    val previewJob = jobs.find { it.id == currentPreview?.id }
    val finder by model.finder.state.collectAsStateWithLifecycle()
    LaunchedEffect(finder.open) {
        if (finder.open) history = false
    }
    BackHandler(currentPreview != null || modelsOpen || finder.open) {
        when {
            finder.settings -> model.finder.edit { it.copy(settings = false) }
            finder.open -> model.finder.close()
            modelsOpen -> modelsOpen = false
            else -> model.closePreview()
        }
    }
    MaterialTheme(colorScheme = colors) {
        jobs.firstOrNull { it.id == removing && it.status != JobStatus.DONE && it.status != JobStatus.TRANSLATING }
            ?.let { job ->
                DiscardActionDialog("¿Quitar de la cola?", job.name, "Quitar", { removing = null }) {
                    removing = null
                    model.removeFromQueue(job.id)
                }
            }
        active?.takeIf { it.id == cancelling }?.let { running ->
            DiscardActionDialog("¿Cancelar esta traducción?", running.name, "Cancelar traducción",
                { cancelling = null }) {
                cancelling = null
                model.cancelTranslation(running.id)
            }
        }
        jobs.firstOrNull { it.id == deleting }?.let { job ->
            AlertDialog(
                onDismissRequest = { deleting = null },
                title = { Text("¿Borrar del historial?") },
                text = { Text("Se borrará la copia de SubFlow de ${job.outputName}. Los archivos exportados seguirán en su carpeta.") },
                confirmButton = {
                    TextButton(enabled = !busy, onClick = {
                        deleting = null
                        model.deleteTranslation(job.id)
                    }) { Text("Borrar", color = colors.error) }
                },
                dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancelar") } }
            )
        }
        Scaffold(
            modifier = Modifier.imePadding(),
            containerColor = colors.background,
            snackbarHost = { SnackbarHost(snack) },
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background),
                    title = {
                        if (finder.open) {
                            Text(if (finder.settings) "Proveedores" else "Buscar subtítulos")
                        } else if (modelsOpen) {
                            Text("Modelos locales", style = MaterialTheme.typography.titleLarge)
                        } else if (previewJob == null) {
                            Row(verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Box(Modifier.size(36.dp).clip(RoundedCornerShape(12.dp))
                                    .background(colors.primaryContainer), contentAlignment = Alignment.Center) {
                                    Icon(painterResource(R.drawable.ic_subflow), contentDescription = null,
                                        tint = colors.onPrimaryContainer, modifier = Modifier.size(23.dp))
                                }
                                Text("SubFlow", fontWeight = FontWeight.SemiBold,
                                    style = MaterialTheme.typography.titleLarge)
                            }
                        } else {
                            Text("Vista previa", style = MaterialTheme.typography.titleLarge)
                        }
                    },
                    navigationIcon = {
                        if (finder.open) TextButton(onClick = {
                            if (finder.settings) model.finder.edit { it.copy(settings = false) } else model.finder.close()
                        }) { Text("Volver") }
                        else if (modelsOpen) TextButton(onClick = { modelsOpen = false }) { Text("Volver") }
                        else if (previewJob != null) TextButton(onClick = model::closePreview) { Text("Volver") }
                    },
                    actions = {
                        if (finder.open) {
                            if (!finder.settings) TextButton(onClick = { model.finder.edit { it.copy(settings = true) } },
                                enabled = !finder.busy) { Text("Proveedores") }
                        } else if (!modelsOpen && previewJob == null) {
                            TextButton(onClick = { modelsOpen = true }) { Text("Modelos") }
                            Choose(theme.title, ThemeMode.entries.map { it to it.title }, model::setTheme)
                        } else if (!modelsOpen && previewJob != null) {
                            TextButton(enabled = !busy && previewJob.status == JobStatus.DONE,
                                onClick = { saveJob(previewJob) }) { Text("Exportar") }
                        }
                    }
                )
            }
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
                if (finder.open) {
                    SubtitleFinderScreen(model.finder, finder)
                } else if (modelsOpen) {
                    LocalModelsScreen(model)
                } else if (currentPreview != null && previewJob != null) {
                    PreviewScreen(currentPreview, previewJob, model) { modelsOpen = true }
                } else {
                    Column(Modifier.widthIn(max = 800.dp).fillMaxWidth()) {
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                            SegmentedButton(selected = !history, onClick = { history = false },
                                shape = SegmentedButtonDefaults.itemShape(0, 3)) { Text("Traducir") }
                            SegmentedButton(selected = false, onClick = model.finder::open,
                                shape = SegmentedButtonDefaults.itemShape(1, 3)) { Text("Buscar") }
                            SegmentedButton(selected = history, onClick = { history = true },
                                shape = SegmentedButtonDefaults.itemShape(2, 3)) { Text("Historial") }
                        }
                        val unfinished = jobs.filter { it.status != JobStatus.DONE }
                        val configured = unfinished.filter { it.config != null && it.id != active?.id }
                        val selectedCount = unfinished.count { it.config == null && it.id in selected }
                        val current = jobs.find { it.id == active?.id }
                        LazyColumn(contentPadding = PaddingValues(20.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (active != null) item("active") {
                                val running = checkNotNull(active)
                                ProgressCard(running, current, model::pause) { cancelling = running.id }
                            }
                            if (history) {
                                val complete = jobs.count { it.status == JobStatus.DONE }
                                item("history-header") {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically) {
                                        Text("Archivos", style = MaterialTheme.typography.titleLarge)
                                        OutlinedButton(enabled = complete > 0 && !busy,
                                            onClick = { pickFolder.launch(null) }) { Text("Exportar terminados") }
                                    }
                                }
                                if (jobs.isEmpty()) item("history-empty") { Text("El historial está vacío.") }
                            } else {
                                item("pick") {
                                    ImportCard { picker.launch(arrayOf("*/*")) }
                                }
                                item("options") {
                                    TranslationSettings(config, model, keyStored, busy)
                                }
                                item("queue-heading") {
                                    Row(verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Text("Cola de traducción", style = MaterialTheme.typography.titleLarge)
                                        StatusLabel(unfinished.size.toString())
                                    }
                                }
                                if (unfinished.isEmpty()) item("queue-empty") {
                                    Text("Sin archivos pendientes.", color = colors.onSurfaceVariant)
                                }
                            }
                            if (!history && unfinished.isNotEmpty()) item("start") {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(modifier = Modifier.fillMaxWidth(),
                                        enabled = selectedCount > 0 && !busy && active == null,
                                        onClick = model::startSelected) { Text("Traducir ($selectedCount)") }
                                    if (configured.size > 1) OutlinedButton(modifier = Modifier.fillMaxWidth(),
                                        enabled = !busy && active == null,
                                        onClick = { model.resume(configured.asReversed().map { it.id }) }) {
                                        Text("Reanudar pendientes")
                                    }
                                }
                            }
                            items(if (history) jobs else unfinished, key = { it.id }) { job ->
                                JobCard(job, selected = !history && job.config == null && job.id in selected,
                                    selectable = !history && job.config == null,
                                    enabled = !busy && active == null,
                                    onToggle = { model.toggle(job.id) },
                                    onPreview = { model.showPreview(job.id) },
                                    onResume = { model.resume(listOf(job.id)) },
                                    onReconfigure = {
                                        model.reconfigure(job.id)
                                        history = false
                                    },
                                    onExport = { saveJob(job) },
                                    onDelete = if (history && !busy && job.status == JobStatus.DONE) {
                                        { deleting = job.id }
                                    } else null,
                                    onRemove = if (!history && !busy && job.status != JobStatus.TRANSLATING &&
                                        job.id != active?.id) {
                                        { removing = job.id }
                                    } else null)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ImportCard(onPick: () -> Unit) {
    val accent = Color(0xFFF1DBFF)
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF4F2E77), Color(0xFF221733))))
            .padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Subtítulos\nal español", Modifier.weight(1f),
                style = MaterialTheme.typography.headlineMedium, color = Color.White,
                fontWeight = FontWeight.SemiBold)
            Box(Modifier.size(58.dp).clip(RoundedCornerShape(18.dp)).background(Color.White.copy(alpha = .12f)),
                contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_subflow), null, Modifier.size(37.dp), tint = accent)
            }
        }
        Text("SRT, ASS/SSA, VTT, SUB, SBV, TTML/DFXP y LRC.",
            style = MaterialTheme.typography.bodyMedium, color = Color(0xFFEBDBFA))
        Button(onClick = onPick, colors = ButtonDefaults.buttonColors(
            containerColor = accent, contentColor = Color(0xFF2F174A))) { Text("Agregar archivos") }
    }
}

@Composable
private fun TranslationSettings(config: JobConfig, model: MainViewModel, keyStored: Boolean, busy: Boolean) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var customLanguage by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val languages = remember {
        val spanish = Locale.forLanguageTag("es")
        MlKitEngine.sourceLanguages.map { code ->
            code to Locale.forLanguageTag(code).getDisplayLanguage(spanish).replaceFirstChar { it.titlecase(spanish) }
        }.sortedBy { it.second }
    }
    val selectedLanguage = languages.find { it.first == config.language }?.second ?: config.language
    val kind = config.kind
    Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Configuración", style = MaterialTheme.typography.titleMedium)
            Text("Motor e idioma de origen", style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Choose(kind.title, model.availableEngines().map { it to it.title }) { selected ->
                    password = ""
                    customLanguage = false
                    model.configure {
                        val code = if (model.languageSupported(it.language, selected)) it.language else "en"
                        it.copy(engine = selected.name, language = code)
                    }
                }
                if (!kind.englishOnly) {
                    val choices = if (kind == EngineKind.GEMINI) languages + ("" to "Otro idioma") else languages
                    Choose(selectedLanguage, choices) { code ->
                        customLanguage = code.isEmpty()
                        if (code.isNotEmpty()) model.configure { it.copy(language = code) }
                    }
                } else {
                    Text("Inglés", Modifier.align(Alignment.CenterVertically))
                }
            }
            kind.gemma?.let {
                val status = model.gemmaLimitation(it) ?: if (model.gemmaInstalled(it)) "Disponible sin conexión."
                else "Descarga de ${it.bytes / 1_000_000} MB al iniciar la traducción."
                Text(status,
                    style = MaterialTheme.typography.bodySmall)
            }
            if (kind == EngineKind.GEMINI) {
                Text("Gemini envía a Google el texto y el contexto de los subtítulos.",
                    style = MaterialTheme.typography.bodySmall)
                if (customLanguage) OutlinedTextField(config.language,
                    { value -> model.configure { it.copy(language = value.trim()) } },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Código de idioma (BCP 47)") })
                OutlinedTextField(config.model, { value -> model.configure { it.copy(model = value) } },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("ID del modelo Gemini") })
                OutlinedTextField(password, { password = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text(if (keyStored) "Cambiar clave de Gemini" else "Clave de la API de Gemini") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !busy && password.isNotBlank(), onClick = {
                        model.saveKey(password)
                        password = ""
                    }) { Text("Guardar clave") }
                    if (keyStored) TextButton(enabled = !busy, onClick = { model.saveKey(null) }) { Text("Quitar") }
                }
                TextButton(onClick = {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey")))
                }) { Text("Obtener clave en Google AI Studio") }
            }
            TextButton(onClick = { expanded = !expanded }) {
                Text(if (expanded) "Ocultar preferencias" else "Preferencias de traducción")
            }
            if (expanded) {
                val tone = TranslationTone.valueOf(config.tone)
                Choose(tone.title, TranslationTone.entries.map { it to it.title }) { selection ->
                    model.configure { it.copy(tone = selection.name) }
                }
                if (kind == EngineKind.GEMINI) {
                    OutlinedTextField(config.genre, { value -> model.configure { it.copy(genre = value) } },
                        modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Género") })
                    OutlinedTextField(config.summary, { value -> model.configure { it.copy(summary = value) } },
                        modifier = Modifier.fillMaxWidth(), minLines = 2, label = { Text("Resumen") })
                    OutlinedTextField(config.geminiRpm, { value -> model.configure { it.copy(geminiRpm = value) } },
                        modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Solicitudes por minuto") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(config.geminiAlternate, { value -> model.configure { it.copy(geminiAlternate = value) } },
                        modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Modelo alterno para HTTP 503") })
                }
                val backups = listOf(EngineKind.ML_KIT, EngineKind.OPUS_CPU, EngineKind.OPUS_FAST).filter {
                    it != kind && model.languageSupported(config.language, it)
                }
                if (backups.isNotEmpty()) {
                    Text("Respaldo local", style = MaterialTheme.typography.labelLarge)
                    Choose(config.localFallback?.title ?: "Sin respaldo",
                        listOf("" to "Sin respaldo") + backups.map { it.name to it.title }) { choice ->
                        model.configure { it.copy(fallbackEngine = choice) }
                    }
                }
                OutlinedTextField(config.glossary, { value -> model.configure { it.copy(glossary = value) } },
                    modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 6, label = { Text("Glosario") },
                    supportingText = { Text("Un término por línea. Usa original = español. Antepón * para nombres propios.") })
                Toggle("Conservar nombres propios", config.keepNames) { value ->
                    model.configure { it.copy(keepNames = value) }
                }
                if (kind == EngineKind.ML_KIT) {
                    Toggle("Usar subtítulos vecinos como contexto", config.mlKitContext) { value ->
                        model.configure { it.copy(mlKitContext = value) }
                    }
                    Toggle("Descargar modelos solo con Wi-Fi", config.wifiOnly) { value ->
                        model.configure { it.copy(wifiOnly = value) }
                    }
                }
            }
        }
    }
}

@Composable
private fun <T> Choose(title: String, options: List<Pair<T, String>>, onSelect: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            for ((option, label) in options) DropdownMenuItem(text = { Text(label) }, onClick = {
                expanded = false
                onSelect(option)
            })
        }
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked, onChange)
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun JobCard(
    job: SubtitleJob, selected: Boolean, selectable: Boolean, enabled: Boolean,
    onToggle: () -> Unit, onPreview: () -> Unit, onResume: () -> Unit, onReconfigure: () -> Unit,
    onExport: () -> Unit, onDelete: (() -> Unit)?, onRemove: (() -> Unit)?
) {
    OutlinedCard {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selectable) Checkbox(selected, { onToggle() })
                Column(Modifier.weight(1f)) {
                    Text(job.name, style = MaterialTheme.typography.titleMedium, maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                    Text(job.outputName, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    job.error?.let { Text(it, color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall) }
                    val stats = job.stats
                    if (stats.requests > 0) {
                        Text("Gemini: ${stats.requests} solicitudes · ${stats.retries} reintentos · " +
                            "${stats.inputTokens} entrada / ${stats.outputTokens} salida / ${stats.thinkingTokens} razonamiento",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    if (stats.localTokens > 0L && stats.elapsedMs > 0L) {
                        val seconds = stats.elapsedMs / 1000.0
                        val duration = String.format(Locale.getDefault(), "%.1f s", seconds)
                        val throughput = String.format(Locale.getDefault(), "%.1f tokens/s", stats.localTokens / seconds)
                        val peak = stats.peakRssKiB?.let { " · Pico del proceso ${it / 1024} MiB" }.orEmpty()
                        Text("Local · $duration · $throughput$peak", style = MaterialTheme.typography.bodySmall)
                    }
                    if (stats.errors.isNotEmpty()) Text(stats.errors.entries.joinToString(" · ") { "${it.key} ×${it.value}" },
                        style = MaterialTheme.typography.bodySmall)
                    stats.lastSwitch?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusLabel(job.format)
                StatusLabel(job.status.title, marked = job.status == JobStatus.DONE)
            }
            if (job.status != JobStatus.TRANSLATING) FlowRow {
                if (job.status == JobStatus.DONE) {
                    TextButton(onClick = onPreview) { Text("Ver y editar") }
                    TextButton(onClick = onExport) { Text("Exportar") }
                    if (onDelete != null) TextButton(onClick = onDelete) {
                        Text("Borrar", color = MaterialTheme.colorScheme.error)
                    }
                } else if (job.config != null) {
                    TextButton(enabled = enabled, onClick = onResume) {
                        Text(if (job.status == JobStatus.FAILED) "Reintentar" else "Continuar")
                    }
                    if (job.status == JobStatus.FAILED && job.replacements.isEmpty()) {
                        TextButton(enabled = enabled, onClick = onReconfigure) { Text("Cambiar ajustes") }
                    }
                }
                if (onRemove != null) TextButton(onClick = onRemove) {
                    Text("Quitar de la cola", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun StatusLabel(text: String, marked: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = CircleShape,
        color = if (marked) colors.primaryContainer else colors.surfaceContainerHigh,
        contentColor = if (marked) colors.onPrimaryContainer else colors.onSurfaceVariant
    ) {
        Text(text, Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun ProgressCard(active: ActiveJob, job: SubtitleJob?, pause: () -> Unit, cancel: () -> Unit) {
    val progress = if (active.preparingModel) active.modelProgress
        else job?.let { it.replacements.size.toFloat() / it.total.coerceAtLeast(1) }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${active.index}/${active.totalFiles} · ${active.name}",
                style = MaterialTheme.typography.titleMedium)
            if (progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            val label = if (active.preparingModel) "Preparando el motor"
                else "${job?.replacements?.size ?: 0} de ${job?.total ?: 0} fragmentos"
            Text(label, style = MaterialTheme.typography.bodySmall)
            active.engineSwitch?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = pause) { Text("Pausar") }
                TextButton(onClick = cancel) {
                    Text("Cancelar traducción", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun DiscardActionDialog(title: String, fileName: String, action: String,
    dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = { Text("$fileName saldrá de la cola y se descartará el avance guardado en SubFlow.") },
        confirmButton = {
            TextButton(onClick = confirm) { Text(action, color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Volver") } }
    )
}

@Composable
private fun PreviewScreen(preview: Preview, job: SubtitleJob, model: MainViewModel, openModels: () -> Unit) {
    var editor by remember(preview.id) { mutableStateOf<SubtitleCue?>(null) }
    val listState = key(preview.id) { rememberLazyListState() }
    val cues = remember(preview.document) { preview.document.cues.filter { it.text.isNotEmpty() } }
    Column(Modifier.widthIn(max = 1000.dp).fillMaxWidth().padding(horizontal = 16.dp)) {
        Text(job.outputName, Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth().padding(end = 38.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Original", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Text("Traducción", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 10.dp, bottom = 10.dp, end = 38.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(cues, key = { it.id }) { cue ->
                    OutlinedCard {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(cue.timing, style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
                            for (line in cue.text) Row(Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(line.text, Modifier.weight(1f).padding(vertical = 6.dp))
                                Text(job.replacements[line.id].orEmpty(),
                                    Modifier.weight(1f).clip(RoundedCornerShape(9.dp))
                                        .background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(6.dp))
                            }
                            if (job.status == JobStatus.DONE) TextButton(onClick = { editor = cue }) { Text("Editar") }
                        }
                    }
                }
            }
            PreviewScrollbar(listState, Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(34.dp)
                .padding(vertical = 10.dp))
        }
    }
    editor?.let { cue ->
        val coroutine = rememberCoroutineScope()
        val installed by model.installedModels.collectAsStateWithLifecycle()
        val download by model.modelDownload.collectAsStateWithLifecycle()
        var chosen by remember { mutableStateOf<LocalModel?>(null) }
        val selectedModel = chosen?.takeIf { it in installed } ?: LocalModel.entries.firstOrNull { it in installed }
        var reviewing by remember(cue.id) { mutableStateOf<Int?>(null) }
        var proposal by remember(cue.id) { mutableStateOf<Pair<Int, String>?>(null) }
        val values = remember(cue.id) {
            mutableStateMapOf<Int, String>().apply {
                cue.text.forEach { put(it.id, job.replacements[it.id].orEmpty()) }
            }
        }
        var error by remember(cue.id) { mutableStateOf<String?>(null) }
        var saving by remember(cue.id) { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { if (!saving && reviewing == null) editor = null },
            title = { Text("Editar traducción") },
            text = {
                Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (selectedModel != null) {
                        Choose(selectedModel.title, LocalModel.entries.filter { it in installed }.map { it to it.title }) {
                            chosen = it
                        }
                    } else if (model.localModelsSupported) {
                        TextButton(onClick = openModels) { Text("Descargar un modelo de revisión") }
                    }
                    for (line in cue.text) {
                        Text(line.text, style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(values[line.id].orEmpty(), { values[line.id] = it },
                            modifier = Modifier.fillMaxWidth(), enabled = !saving && reviewing == null,
                            label = { Text("Traducción") })
                        if (selectedModel != null) {
                            val canReview = !saving && reviewing == null && download == null
                            fun requestProposal(useDraft: Boolean) {
                                val current = values[line.id].orEmpty()
                                reviewing = line.id
                                proposal = null
                                error = null
                                coroutine.launch {
                                    try {
                                        val text = model.suggestLine(job, cue.id, line.id,
                                            current.takeIf { useDraft }, selectedModel)
                                        if (text.trim() == current.trim()) {
                                            error = "La propuesta coincide con la traducción actual"
                                        } else {
                                            proposal = line.id to text
                                        }
                                    } catch (failure: Exception) {
                                        if (failure is kotlinx.coroutines.CancellationException) throw failure
                                        error = failure.message ?: "No se pudo revisar la línea"
                                    } finally {
                                        reviewing = null
                                    }
                                }
                            }
                            if (selectedModel != LocalModel.TRANSLATEGEMMA) {
                                TextButton(enabled = canReview, onClick = { requestProposal(true) }) {
                                    Text("Revisar con contexto")
                                }
                            }
                            TextButton(enabled = canReview, onClick = { requestProposal(false) }) {
                                Text(if (reviewing == line.id) "Generando propuesta…" else "Retraducir desde el original")
                            }
                        }
                        proposal?.takeIf { it.first == line.id }?.let { (_, text) ->
                            Text(text, color = MaterialTheme.colorScheme.primary)
                            TextButton(onClick = { values[line.id] = text; proposal = null }) { Text("Usar propuesta") }
                        }
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                Button(enabled = !saving && reviewing == null, onClick = {
                    saving = true
                    coroutine.launch {
                        error = model.saveEdits(job.id, values.toMap())
                        saving = false
                        if (error == null) editor = null
                    }
                }) { Text("Guardar") }
            },
            dismissButton = {
                TextButton(enabled = !saving && reviewing == null, onClick = { editor = null }) { Text("Cerrar") }
            }
        )
    }
}

private val EngineKind.title get() = when (this) {
    EngineKind.OPUS_CPU -> "Opus-MT CPU"
    EngineKind.OPUS_FAST -> "Opus-MT rápido"
    EngineKind.ML_KIT -> "ML Kit"
    EngineKind.GEMINI -> "Gemini"
    else -> checkNotNull(gemma).label
}

private val TranslationTone.title get() = when (this) {
    TranslationTone.NEUTRAL -> "Tono neutro"
    TranslationTone.LATIN_AMERICAN -> "Tono latino"
    TranslationTone.INFORMAL -> "Tono informal"
    TranslationTone.FORMAL -> "Tono formal"
}

private val JobStatus.title get() = when (this) {
    JobStatus.PENDING -> "Pendiente"
    JobStatus.TRANSLATING -> "Traduciendo"
    JobStatus.PAUSED -> "Pausado"
    JobStatus.DONE -> "Terminado"
    JobStatus.FAILED -> "Error"
}
