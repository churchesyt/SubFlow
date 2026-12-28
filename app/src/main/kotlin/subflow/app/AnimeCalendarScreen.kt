package subflow.app

import android.graphics.BitmapFactory
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.net.URI
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.TemporalAdjusters
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json

private val covers = SubtitleHttp(minimumIntervalMs = 150)
private val dayFormat = DateTimeFormatter.ofPattern("EEEE d MMM")
private val dateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
private val timeFormat = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)

@Composable
internal fun AnimeCalendarScreen(config: JobConfig,
    libraryEntries: List<CalendarLibraryEntry>, jobs: List<SubtitleJob>,
    openTranslation: (String) -> Unit, openSubtitles: (CalendarAnime, Int) -> Unit
) {
    val api = remember { AniListCalendar() }
    val app = LocalContext.current.applicationContext as SubFlowApplication
    val follows by app.follows.rules.collectAsState()
    var followSettings by rememberSaveable { mutableStateOf(false) }
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    var weekOffset by rememberSaveable { mutableIntStateOf(0) }
    var catalog by rememberSaveable { mutableStateOf(false) }
    var libraryOpen by rememberSaveable { mutableStateOf(false) }
    var season by rememberSaveable { mutableStateOf(AnimeSeason.at(today)) }
    var year by rememberSaveable { mutableIntStateOf(today.year) }
    var filter by rememberSaveable { mutableStateOf("") }
    var retry by rememberSaveable { mutableIntStateOf(0) }
    var selected by rememberSaveable(stateSaver = Saver<CalendarAnime?, String>(
        save = { it?.let { anime -> Json.encodeToString(anime) } },
        restore = { Json.decodeFromString<CalendarAnime>(it) }
    )) { mutableStateOf<CalendarAnime?>(null) }
    val list = rememberLazyListState()
    val start = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(weekOffset.toLong())

    BackHandler(selected != null || libraryOpen) {
        if (libraryOpen) libraryOpen = false else selected = null
    }
    if (libraryOpen) {
        CalendarLibraryScreen(libraryEntries, jobs, openTranslation) { libraryOpen = false }
        return
    }
    val anime = selected
    if (anime != null) {
        val existing = follows[anime.id]
        AnimeEpisodeList(anime, api, zone, { selected = null }, existing != null,
            { followSettings = true }) { openSubtitles(anime, it) }
        if (followSettings) FollowSettings(anime, config, existing, { followSettings = false },
            app.follows::save, { app.follows.stop(anime.id) })
        return
    }

    val weekly by calendarLoad(start, zone, catalog, retry) { if (catalog) emptyList() else api.week(start, zone) }
    val seasonal by calendarLoad(year, season, catalog, retry) { if (catalog) api.season(year, season) else emptyList() }
    LaunchedEffect(catalog, start, year, season) { list.scrollToItem(0) }

    LazyColumn(Modifier.widthIn(max = 800.dp).fillMaxSize(), state = list, contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            TextButton(onClick = { libraryOpen = true }) { Text("Biblioteca") }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(!catalog, { catalog = false }, SegmentedButtonDefaults.itemShape(0, 2)) { Text("Semana") }
                SegmentedButton(catalog, { catalog = true }, SegmentedButtonDefaults.itemShape(1, 2)) { Text("Temporada") }
            }
            if (catalog) {
                CalendarPeriod(year.toString(), year > 1900, year < today.year + 10,
                    { year-- }, { year++ })
                var expanded by remember { mutableStateOf(false) }
                Box {
                    OutlinedButton(onClick = { expanded = true }) { Text(season.label) }
                    DropdownMenu(expanded, { expanded = false }) {
                        AnimeSeason.entries.forEach { option ->
                            DropdownMenuItem(text = { Text(option.label) }, onClick = {
                                season = option
                                expanded = false
                            })
                        }
                    }
                }
            } else {
                CalendarPeriod(start.format(dateFormat) + " – " + start.plusDays(6).format(dateFormat),
                    weekOffset > -520, weekOffset < 520, { weekOffset-- }, { weekOffset++ })
                if (weekOffset != 0) TextButton(onClick = { weekOffset = 0 }) { Text("Semana actual") }
            }
            OutlinedTextField(filter, { filter = it }, label = { Text("Buscar por título") },
                modifier = Modifier.fillMaxWidth(), singleLine = true)
        }

        val result = if (catalog) seasonal else weekly
        if (result == null || result.isFailure) {
            item { CalendarLoadStatus(result) { retry++ } }
        } else if (catalog) {
            val shows = seasonal?.getOrNull().orEmpty().filter { it.matches(filter) }
            if (shows.isEmpty()) item { Text("No se encontraron animes para esta temporada.") }
            items(shows, key = { it.id }) { show ->
                AnimeCalendarCard(show, show.nextAiringEpisode?.let {
                    "Próximo episodio " + it.episode + " · " + it.instant.atZone(zone).format(dateFormat)
                }.orEmpty()) { selected = show }
            }
        } else {
            val days = weekly?.getOrNull().orEmpty().filter { it.media?.matches(filter) == true }
                .groupBy { it.instant.atZone(zone).toLocalDate() }
            if (days.isEmpty()) item { Text("No se encontraron episodios para esta semana.") }
            days.toSortedMap().forEach { (day, entries) ->
                item(day) { Text(day.format(dayFormat), style = MaterialTheme.typography.titleLarge) }
                items(entries.sortedBy { it.airingAt }, key = { "air-" + it.media?.id + "-" + it.episode }) { airing ->
                    val show = checkNotNull(airing.media)
                    AnimeCalendarCard(show, "Episodio " + airing.episode + " · " +
                        airing.instant.atZone(zone).format(timeFormat)) { selected = show }
                }
            }
        }
    }
}

@Composable
private fun CalendarLibraryScreen(entries: List<CalendarLibraryEntry>, jobs: List<SubtitleJob>,
    openTranslation: (String) -> Unit, back: () -> Unit) {
    val context = LocalContext.current
    val jobsById = remember(jobs) { jobs.associateBy { it.id } }
    var openError by remember { mutableStateOf(false) }
    LazyColumn(Modifier.widthIn(max = 800.dp).fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            TextButton(onClick = back) { Text("Volver al calendario") }
            Text("Biblioteca", style = MaterialTheme.typography.headlineSmall)
            if (entries.isEmpty()) Text("Las descargas y traducciones que inicies desde la agenda aparecerán aquí.")
            if (openError) Text("No se pudo abrir el archivo guardado.")
        }
        items(entries, key = { it.id }) { entry ->
            val job = jobsById[entry.jobId]
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(entry.name ?: entry.release, style = MaterialTheme.typography.titleMedium)
                        Text("Episodio " + entry.episode + " · " + (entry.provider?.label ?: "Seguimiento") + " · " +
                        entry.language + " · " + entry.status(job))
                    (entry.error ?: job?.error)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    listOfNotNull(entry.uri?.let { "Abrir descarga" to it },
                        entry.translatedUri?.let { "Abrir traducción" to it }).forEach { (label, uri) ->
                        TextButton(onClick = {
                            val intent = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri),
                                exportMime(entry.name.orEmpty())).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            openError = runCatching { context.startActivity(intent) }.isFailure
                        }) { Text(label) }
                    }
                    if (job?.status == JobStatus.DONE) {
                        TextButton(onClick = { openTranslation(job.id) }) { Text("Ver traducción") }
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarPeriod(label: String, canBack: Boolean, canNext: Boolean, back: () -> Unit, next: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = back, enabled = canBack) { Text("Anterior") }
        Text(label, Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        TextButton(onClick = next, enabled = canNext) { Text("Siguiente") }
    }
}

@Composable
private fun AnimeEpisodeList(anime: CalendarAnime, api: AniListCalendar, zone: ZoneId, back: () -> Unit,
    following: Boolean, follow: () -> Unit,
    openSubtitles: (Int) -> Unit) {
    var retry by remember { mutableIntStateOf(0) }
    val schedule by calendarLoad(anime.id, retry) { api.episodes(anime.id) }
    val episodes = calendarEpisodes(anime, schedule?.getOrNull().orEmpty())
    LazyColumn(Modifier.widthIn(max = 800.dp).fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            TextButton(onClick = back) { Text("Volver al calendario") }
            TextButton(onClick = follow) { Text(if (following) "Configurar seguimiento" else "Seguir anime") }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CalendarCover(anime)
                Column {
                    Text(anime.name, style = MaterialTheme.typography.headlineSmall)
                    Text(listOfNotNull(anime.season?.label, anime.seasonYear?.toString()).joinToString(" "))
                }
            }
        }
        if (schedule == null || schedule?.isFailure == true) item { CalendarLoadStatus(schedule) { retry++ } }
        if (schedule?.isSuccess == true && episodes.isEmpty()) item { Text("AniList aún no tiene episodios para este anime.") }
        items(episodes, key = { it.number }) {
            ListItem(headlineContent = { Text("Episodio " + it.number) }, supportingContent = {
                val local = it.time?.atZone(zone)
                Text(local?.let { date -> date.format(dateFormat) + " · " + date.format(timeFormat) }
                    ?: "Sin fecha confirmada")
            }, trailingContent = {
                val episode = it.number
                TextButton(onClick = { openSubtitles(episode) }) { Text("Subtítulos") }
            })
        }
    }
}

@Composable
private fun AnimeCalendarCard(anime: CalendarAnime, subtitle: String, open: () -> Unit) {
    OutlinedCard(onClick = open, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CalendarCover(anime)
            Column {
                Text(anime.name, style = MaterialTheme.typography.titleMedium)
                if (subtitle.isNotEmpty()) Text(subtitle, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun CalendarCover(anime: CalendarAnime) {
    val url = anime.coverImage?.medium
    val image by calendarLoad(url) {
        url?.let {
            val bytes = covers.image(URI.create(it)) { host -> host == "s4.anilist.co" }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        }
    }
    val bitmap: ImageBitmap? = image?.getOrNull()
    Surface(modifier = Modifier.size(52.dp, 74.dp), shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant) {
        if (bitmap != null) Image(bitmap, contentDescription = null, contentScale = ContentScale.Crop)
    }
}

@Composable
private fun CalendarLoadStatus(result: Result<*>?, retry: () -> Unit) {
    if (result == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    } else {
        Text(providerError(checkNotNull(result.exceptionOrNull()) as Exception))
        TextButton(onClick = retry) { Text("Reintentar") }
    }
}

@Composable
private fun <T> calendarLoad(vararg keys: Any?, load: suspend () -> T): State<Result<T>?> =
    produceState<Result<T>?>(null, *keys) {
        value = null
        value = try {
            Result.success(load())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
    }
