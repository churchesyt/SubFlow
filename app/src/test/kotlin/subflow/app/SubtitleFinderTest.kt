package subflow.app

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream

class SubtitleFinderTest {
    @Test fun subtitleCatMatchesEpisodeVariantsAndEscapesRawDownloadPaths() {
        val page = URI.create("https://www.subtitlecat.com/index.php")
        val query = EpisodeQuery("Kemonokko Tsuushin", 1, 2)
        val releases = subtitleCatReleases(page, """
            <a href="subs/1/named.html">Watch Kemonokko Tsuushin Episode 2 Online in 4K</a>
            <a href="subs/2/dashed.html">[Group] Kemonokko Tsuushin - 02 [1080p].eng</a>
            <a href="subs/3/plain.html">Kemonokko Tsuushin The Animation 02</a>
            <a href="subs/4/other.html">Kemonokko Tsuushin The Animation 03</a>
            <a href="subs/5/season.html">Kemonokko Tsuushin S02E02</a>
        """, query)
        assertEquals(listOf("/subs/1/named.html", "/subs/2/dashed.html", "/subs/3/plain.html"),
            releases.map { it.first.path })
        val tracks = subtitleCatTracks(releases[1].first,
            """<a id="download_es-419" href="/subs/2/[Group] Kemonokko Tsuushin - 02-es-419.srt">Download</a>""",
            releases[1].second)
        assertEquals("/subs/2/%5BGroup%5D%20Kemonokko%20Tsuushin%20-%2002-es-419.srt", tracks.single().url?.rawPath)
    }

    @Test fun subtitleCatFindsMatchingEpisodeAndOnlyDownloadableTracks() {
        val search = URI.create("https://www.subtitlecat.com/index.php?search=Hawkeye")
        val releases = subtitleCatReleases(search, """
            <a href="subs/326/Hawkeye.S01E05.html">Hawkeye.S01E05</a>
            <a href="subs/326/Hawkeye.S01E04.html">Hawkeye.S01E04</a>
        """, EpisodeQuery("Hawkeye", 1, 5))
        val (page, title) = releases.single()
        val tracks = subtitleCatTracks(page, """
            <a id="download_en" href="/subs/329/Hawkeye-en.srt">Download</a>
            <a id="download_es-419" href="/subs/329/Hawkeye-es-419.srt">Download</a>
            <a id="download_es" href="https://example.org/subs/329/Hawkeye-es.srt">Download</a>
            <button id="translate_fr">Translate</button>
        """, title)
        assertEquals(listOf("en", "es-419"), tracks.map { it.language })
        assertEquals("/subs/329/Hawkeye-en.srt", tracks.first().url?.path)
    }

    @Test fun publishesTracksBeforeAStalledProviderTimesOut() = runBlocking {
        val episode = EpisodeQuery("Amber Road", 1, 4)
        val hit = SubtitleHit(Provider.TOSHO, "1", "Amber Road S01E04", "es", "ass")
        val stalled = object : SubtitleProvider {
            override val provider = Provider.TOSHO
            override suspend fun search(query: EpisodeQuery): List<SubtitleHit> = error("Use progressive search")
            override suspend fun search(query: EpisodeQuery, onHits: (List<SubtitleHit>) -> Unit): List<SubtitleHit> {
                onHits(listOf(hit))
                kotlinx.coroutines.awaitCancellation()
            }
            override suspend fun download(hit: SubtitleHit, query: EpisodeQuery): DownloadedSubtitle = error("Unused")
        }
        val updates = mutableListOf<SearchResults>()
        val result = SubtitleSearch(timeoutMs = 250).search(listOf(stalled), episode) { updates += it }
        assertEquals(listOf(hit), updates.first().hits)
        assertTrue(updates.first().errors.isEmpty())
        assertEquals(listOf(hit), result.hits)
        assertTrue(result.errors.containsKey(Provider.TOSHO))
    }
    private val query = EpisodeQuery("Amber Road", 2, 4)

    @Test fun validatesSeriesSeasonAndEpisodeIndependentlyOfProviderIds() {
        assertEquals(query, videoQuery("[Team] Amber.Road.S02E04.1080p.mkv"))
        assertEquals(query, videoQuery("[Team] Amber Road Season 2 - 04v2 [1080p].mkv"))
        assertFalse(matchesEpisode("Amber Roads - S02E04", query))
        assertFalse(matchesEpisode("Amber Road - S01E04", query, declaredSeason = 2))
        assertFalse(matchesEpisode("Amber Road - S02E14", query))
        assertTrue(matchesEpisode("[Team] Amber Road - 04", query, declaredSeason = 2))
    }

    @Test fun parsesOnlyMatchingSubtitleAttachmentsWithSafeHosts() {
        val details = json("""
            {"files":[{"filename":"Amber Road S02E04.mkv","attachments":[
                {"id":1,"type":"subtitle","url":"https://storage.animetosho.net/attachments/5/a.xz",
                    "info":{"language_code":"spa","format":"ASS","default":true}},
                {"id":2,"type":"subtitle","url":"https://storage.animetosho.net/attachments/5/b.xz",
                    "info":{"language_code":"eng","format":"ASS","name":"Signs & Songs","forced":true}},
                {"id":3,"type":"subtitle","url":"https://animetosho.net.example.org/a.xz","info":{"format":"ASS"}},
                {"id":4,"type":"subtitle","url":"track4.ass.xz","info":{"format":"ASS"}}]},
                {"filename":"Amber Road S02E05.mkv","attachments":[
                {"id":8,"type":"subtitle","url":"https://storage.animetosho.net/a.xz","info":{"format":"ASS"}}]}]}
        """)
        val tracks = parseToshoTracks(details, query, 2, 10.0)
        assertEquals(listOf("1", "2"), tracks.map { it.id })
        assertTrue(tracks[0].spanish && tracks[0].default)
        assertTrue(tracks[1].signs && tracks[1].forced)
        assertThrows(IllegalArgumentException::class.java) {
            checkedUrl(URI.create("https://example.com@evil.example/file.xz")) { it == "example.com" }
        }
    }

    @Test fun verifiesEpisodeAndLanguagesInCloudProviderPayloads() {
        val open = json("""
            {"data":[{"attributes":{"language":"es","feature_details":{"parent_title":"Amber Road",
              "season_number":2,"episode_number":4},"files":[{"file_id":42,"file_name":"episode.srt"}]}}]}
        """)
        assertTrue(parseOpenTracks(open, query).single().spanish)
        assertEquals(emptyList<SubtitleHit>(), parseOpenTracks(open, query.copy(episode = 5)))
        val subdl = json("""
            {"status":true,"results":[{"name":"Amber Road"}],"subtitles":[
                {"season":2,"episode":4,"lang":"Spanish","url":"/subtitle/pack.zip","unpack_files":[
                {"file_n_id":"ok","season":2,"episode":4,"language":"ES","format":"ass","url":"/subtitle/pack/ok"}]}]}
        """)
        assertEquals("ok", parseSubDlTracks(subdl, query).single().id)
        assertTrue(parseSubDlTracks(subdl, query).single().spanish)
    }

    @Test fun readsReleaseLevelTracksOnlyWhenTheyBelongToOneMatchingEpisode() {
        val track = """{"id":42,"type":"subtitle","url":"https://storage.animetosho.net/attachments/a.xz",
                       "info":{"format":"ASS","language_code":"spa","default":true}}"""
        val file = """{"filename":"Amber Road S02E04.mkv"}"""
        val root = json("""{"attachments":[$track],"files":[$file]}""")
        assertTrue(parseToshoTracks(root, query, null, null).single().spanish)
        assertTrue(parseToshoTracks(root, query.copy(episode = 5), null, null).isEmpty())
        val pack = json("""{"is_batch":true,"attachments":[$track],"files":[$file,{"filename":"Amber Road S02E05.mkv"}]}""")
        assertTrue(parseToshoTracks(pack, query, null, null).isEmpty())
        assertEquals("https://feed.animetosho.net", toshoBase("https://animetosho.net"))
    }

    @Test fun decodesTheRealReleaseLevelSpanishTrackWhenFixtureIsProvided() {
        val path = System.getProperty("subflow.liveSubtitleFixtures")
        assumeNotNull(path)
        val root = File(checkNotNull(path))
        val detail = root.resolve("seitokai-detail.json")
        org.junit.Assume.assumeTrue(detail.isFile)
        val episode = EpisodeQuery("Seitokai ni mo Ana wa Aru", 1, 8)
        val hit = parseToshoTracks(json(detail.readText()), episode, null, null).single { it.id == "3835549" }
        assertTrue(hit.spanish)
        val subtitle = root.resolve("seitokai-track.xz").inputStream().use { decodeSubtitle(it, "/track.xz", episode, hit) }
        assertEquals("Seitokai ni mo Ana wa Aru - S01E08.es.ass", subtitle.name)
        assertTrue(subtitle.bytes.decodeToString().contains("[Script Info]"))
    }

    @Test fun readsTsukiHimeTextTracksForTheMatchingEpisode() {
        val detail = json("""
            {"name":"Amber Road S02E04","files":[{"id":55,"filename":"Amber.Road.S02E04.mkv","attachments":[
            {"id":42,"type":1,"info":{"codec":"ASS","lang":"es","tracknum":3,"default":1}},
            {"id":43,"type":0,"info":{"name":"Font.ttf"}}]},
            {"id":56,"filename":"Amber.Road.S01E04.mkv","attachments":[
            {"id":44,"type":1,"info":{"codec":"SRT","lang":"en","tracknum":1}}]}]}
        """)
        val track = parseTsukiTracks(detail, query).single()
        assertTrue(track.default && track.spanish)
        assertEquals("https://storage.tsukihime.org/attach/0000002A/Amber.Road.S02E04_track3.es.ass.xz", track.url.toString())
    }

    @Test fun supportsAlternateReleaseTitlesWithoutMixingSeasonsOrEpisodes() {
        val aliases = setOf("Even the Student Council Has Its Holes!")
        val episode = EpisodeQuery("Seitokai ni mo Ana wa Aru", 1, 8)
        val alternate = "[Shika] Even the Student Council Has Its Holes S01E08v2 (Multi-Subs)"
        assertTrue(matchesIndexedEpisode(alternate, episode, aliases, null))
        assertFalse(matchesIndexedEpisode(alternate, episode.copy(season = 2), aliases, null))
        assertFalse(matchesIndexedEpisode(alternate, episode.copy(episode = 7), aliases, null))
        val release = json("""
            {"title":"[Judas] Seitokai ni mo Ana wa Aru S01E08","files":[{"filename":"[Judas] Nama-Anaru - S01E08.mkv"}],
             "attachments":[{"id":321,"type":"subtitle","url":"https://storage.animetosho.net/attachments/a.xz",
              "info":{"format":"SRT","language_code":"eng"}}]}
        """)
        assertEquals("321", parseToshoTracks(release, episode, null, null).single().id)
    }

    @Test fun findsTheEpisodeCatalogsWhenLiveNetworkVerificationIsEnabled() = runBlocking {
        val path = System.getProperty("subflow.liveSubtitleFixtures")
        assumeNotNull(path)
        org.junit.Assume.assumeTrue(File(checkNotNull(path), "verify-live-catalogs").isFile)
        val query = EpisodeQuery("Seitokai ni mo Ana wa Aru", 1, 8)
        val start = System.nanoTime()
        val firstTrackMs = mutableMapOf<Provider, Long>()
        val result = SubtitleSearch().search(listOf(
            AnimeToshoProvider("https://feed.animetosho.net", {}, SubtitleHttp()),
            TsukiHimeProvider(SubtitleHttp())
        ), query) { progress ->
            progress.hits.filter { it.unavailable == null }.forEach {
                firstTrackMs.putIfAbsent(it.provider, (System.nanoTime() - start) / 1_000_000)
            }
        }
        for (provider in listOf(Provider.TOSHO, Provider.TSUKIHIME)) {
            val hits = result.hits.filter { it.provider == provider }
            val names = hits.map { it.release }.distinct()
            println("${provider.label}: ${names.size} releases, ${hits.count { it.unavailable == null }} pistas, primera pista en ${firstTrackMs[provider]} ms")
            assertTrue("${provider.label}: ${result.errors}; $names", names.size > 1)
            assertTrue("${provider.label}: sin pistas comprobadas", firstTrackMs.containsKey(provider))
        }
    }

    @Test fun decodesThePublicTsukiHimeTrackWhenFixtureIsProvided() {
        val path = System.getProperty("subflow.liveSubtitleFixtures")
        assumeNotNull(path)
        val root = File(checkNotNull(path))
        val detail = root.resolve("tsuki-detail.json")
        org.junit.Assume.assumeTrue(detail.isFile)
        val episode = EpisodeQuery("Farming Life in Another World", 2, 3)
        val hit = parseTsukiTracks(json(detail.readText().removePrefix("\uFEFF")), episode).single { it.default }
        val subtitle = root.resolve("tsuki-track.xz").inputStream().use {
            decodeSubtitle(it, checkNotNull(hit.url).path, episode, hit)
        }
        assertEquals("Farming Life in Another World - S02E03.en.ass", subtitle.name)
    }

    @Test fun streamsXzAndPreservesFormatTimingAndStylesWhileNormalizingEncoding() {
        val ass = "[Script Info]\r\nScriptType: v4.00+\r\n[Events]\r\n" +
            "Dialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,{\\an8}Café\\NSeñor\r\n"
        val zipped = ByteArrayOutputStream().apply {
            XZOutputStream(this, LZMA2Options(1)).use { it.write(ass.toByteArray(Charsets.ISO_8859_1)) }
        }.toByteArray()
        val hit = SubtitleHit(Provider.TOSHO, "1", "release", "es", "srt")
        val decoded = decodeSubtitle(ByteArrayInputStream(zipped), "/file.xz", query, hit)
        assertEquals("Amber Road - S02E04.es.ass", decoded.name)
        assertEquals(ass, decoded.bytes.decodeToString())
        assertThrows(java.io.IOException::class.java) {
            decodeSubtitle(ByteArrayInputStream(zipped.copyOf(zipped.size - 8)), "/file.xz", query, hit)
        }
    }

    @Test fun selectsOnlyTheRequestedEpisodeFromAZip() {
        val archive = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zip ->
                for (number in listOf(3, 4)) {
                    zip.putNextEntry(ZipEntry("folder/Amber.Road.S02E0$number.srt"))
                    zip.write("1\n00:00:01,000 --> 00:00:02,000\nDialogue $number.\n".encodeToByteArray())
                    zip.closeEntry()
                }
            }
        }.toByteArray()
        val decoded = decodeSubtitle(ByteArrayInputStream(archive), "/file.zip", query,
            SubtitleHit(Provider.SUBDL, "1", "release", "eng", "zip"))
        assertTrue(decoded.bytes.decodeToString().contains("Dialogue 4."))
    }

    @Test fun cachesSuccessfulProvidersAndStillReturnsResultsWhenAnotherFails() = runBlocking {
        var calls = 0
        fun stub(kind: Provider, hits: () -> List<SubtitleHit>) = object : SubtitleProvider {
            override val provider = kind
            override suspend fun search(query: EpisodeQuery) = hits()
            override suspend fun download(hit: SubtitleHit, query: EpisodeQuery): DownloadedSubtitle = error("unused")
        }
        val providers = listOf(stub(Provider.TOSHO) {
            calls++
            listOf(SubtitleHit(Provider.TOSHO, "1", "release", "en", "ass"),
                SubtitleHit(Provider.TOSHO, "2", "release", "es", "ass"))
        }, stub(Provider.OPEN) { throw IllegalStateException("Cuota") })
        val search = SubtitleSearch()
        repeat(2) {
            val result = search.search(providers, query)
            assertEquals(listOf("es", "en"), result.hits.map { it.language })
            assertEquals("Cuota", result.errors[Provider.OPEN])
        }
        assertEquals(1, calls)
    }

    @Test fun decodesTheLiveAnimeToshoContractWhenFixtureIsProvided() {
        val path = System.getProperty("subflow.liveSubtitleFixtures")
        assumeNotNull(path)
        val dir = File(checkNotNull(path))
        val tracks = parseToshoTracks(json(dir.resolve("detail.json").readText()),
            EpisodeQuery("Frieren", 1, 1), 1, null)
        assertTrue(tracks.any { it.forced && it.signs })
        val hit = tracks.first { it.default && !it.forced }
        val result = dir.resolve("track.xz").inputStream().use {
            decodeSubtitle(it, "/attachment.xz", EpisodeQuery("Frieren", 1, 1), hit)
        }
        assertEquals("Frieren - S01E01.en.ass", result.name)
        assertTrue(result.bytes.decodeToString().contains("[Script Info]"))
    }

    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
}
