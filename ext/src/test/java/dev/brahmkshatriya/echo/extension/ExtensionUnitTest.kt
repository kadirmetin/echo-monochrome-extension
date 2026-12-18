package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.common.helpers.ClientException
import dev.brahmkshatriya.echo.common.models.Album
import dev.brahmkshatriya.echo.common.models.Artist
import dev.brahmkshatriya.echo.common.models.Feed.Companion.loadAll
import dev.brahmkshatriya.echo.common.models.Playlist
import dev.brahmkshatriya.echo.common.models.Shelf
import dev.brahmkshatriya.echo.common.models.Track
import dev.brahmkshatriya.echo.common.models.TrackDetails
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Hits the live Monochrome catalog (no session needed). Playback needs Echo's WebView, so it is tested on device.
class ExtensionUnitTest {
    private val extension = MonochromeExtension().apply { setSettings(MockedSettings()) }

    private fun live(block: suspend () -> Unit) = runBlocking { block() }

    private fun List<Shelf>.tracks() = filterIsInstance<Shelf.Lists.Tracks>().flatMap { it.list }
    private fun List<Shelf>.items() =
        filterIsInstance<Shelf.Item>().map { it.media } + filterIsInstance<Shelf.Lists.Items>().flatMap { it.list }

    @Test
    fun dateParsing() {
        val date = Mapper.date("2016-11-25T00:00:00.000Z")!!
        assertEquals(2016, date.year)
        assertEquals(11, date.month)
        assertEquals(25, date.day)
        assertNull(Mapper.date(null))
        assertNull(Mapper.date("garbage"))
    }

    @Test
    fun homeFeed() = live {
        val feed = extension.loadHomeFeed()
        println("Tabs: ${feed.tabs.map { it.title }}")
        val shelves = feed.getPagedData(feed.tabs.firstOrNull()).pagedData.loadAll()
        shelves.forEach { println("${it.title}: ${(it as? Shelf.Lists<*>)?.list?.size}") }
        assertTrue(shelves.tracks().isNotEmpty())
        // A genre tab loads too.
        feed.tabs.getOrNull(1)?.let { assertTrue(feed.getPagedData(it).pagedData.loadAll().isNotEmpty()) }
    }

    @Test
    fun searchArtistAlbumRadio() = live {
        val shelves = extension.loadSearchFeed("daft punk").loadAll()
        val track = shelves.tracks().first()
        println("Track: ${track.title} by ${track.artists.map { it.name }} (${track.id})")
        assertTrue(track.streamables.isNotEmpty())

        val artist = shelves.items().filterIsInstance<Artist>().first()
        val loadedArtist = extension.loadArtist(artist)
        println("Artist: ${loadedArtist.name}, banner=${loadedArtist.banners.isNotEmpty()}")
        val artistShelves = extension.loadFeed(loadedArtist).loadAll()
        artistShelves.forEach { println("  ${it.title}: ${(it as? Shelf.Lists<*>)?.list?.size}") }
        assertTrue(artistShelves.tracks().isNotEmpty())

        val album = artistShelves.items().filterIsInstance<Album>().first()
        val loadedAlbum = extension.loadAlbum(album)
        val albumTracks = extension.loadTracks(loadedAlbum).loadAll()
        println("Album: ${loadedAlbum.title} (${loadedAlbum.releaseDate}), ${albumTracks.size} tracks")
        assertTrue(albumTracks.isNotEmpty())
        extension.loadFeed(loadedAlbum)?.loadAll()?.let { println("  related albums: ${it.items().size}") }

        val radio = extension.radio(track, null)
        val radioTracks = extension.loadTracks(radio).loadAll()
        println("${radio.title}: ${radioTracks.take(3).map(Track::title)}")
        assertTrue(radioTracks.isNotEmpty())
    }

    @Test
    fun genreNamesAreLocalized() = live {
        // Conductor returns German names (98 = "Klassik"); Deezer gives the requested language.
        assertEquals("Classical", DeezerApi(okhttp3.OkHttpClient()).genres("en").first { it.id == 98 }.name)
    }

    @Test
    fun blockedArtistsAreHidden() = live {
        val blocking = MonochromeExtension().apply { setSettings(MockedSettings(mapOf("blocked_artists" to " daft PUNK , "))) }
        val tracks = blocking.loadSearchFeed("daft punk").loadAll().tracks()
        assertTrue(tracks.none { track -> track.artists.any { it.name.equals("Daft Punk", true) } })
    }

    @Test
    fun blankSearchShowsGenres() = live {
        val grid = extension.loadSearchFeed(" ").loadAll().filterIsInstance<Shelf.Lists.Categories>().single()
        println("Genres: ${grid.list.map { it.title }}")
        assertTrue(grid.list.first().feed!!.loadAll().isNotEmpty())
    }

    @Test
    fun chartPlaylistIsMatched() = live {
        // "Top Turkey" from Deezer's charts account, matched to Monochrome tracks.
        val playlist = extension.loadPlaylist(Playlist("dz:1116189071", "", false))
        val page = extension.loadTracks(playlist).getPagedData(null).pagedData.loadPage(null)
        println("${playlist.title}: ${page.data.size} matched of the first page, ${page.data.take(3).map(Track::title)}")
        assertTrue(page.data.size >= 15)
        assertTrue(page.continuation != null)
    }

    @Test
    fun trackFeed() = live {
        val track = extension.loadSearchFeed("daft punk get lucky").loadAll().tracks().first()
        val shelves = extension.loadFeed(track).loadAll()
        shelves.forEach { println("${it.title}: ${(it as? Shelf.Lists<*>)?.list?.size}") }
        assertTrue(shelves.any { it.id == "radio" })
    }

    @Test
    fun accountRecordsRoundTrip() {
        // Shapes as monochrome.st stores them: an old TIDAL-era record and a current one.
        val sync = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"library":{"tracks":{
                "58990486":{"id":58990486,"title":"Kuzu Kuzu","duration":233,"artist":{"id":1,"name":"Tarkan"},
                  "album":{"id":2,"title":"Karma","cover":"aa3d1b5c-3e8f-4b4a-9c51-3b3a1c2d4e5f"},"isrc":"TR1790900370","addedAt":1},
                "x:new":{"id":"x:new","title":"Dudu","duration":277,"artists":[{"id":"x:t","name":"Tarkan"}],"addedAt":2}},
              "albums":{},"artists":{"x:t":{"id":"x:t","name":"Tarkan","picture":"https://img/t.jpg","addedAt":3}}},
             "history":[{"id":"x:new","title":"Dudu","timestamp":5}],
             "userPlaylists":{"p1":{"id":"p1","name":"Road","tracks":[{"id":"x:new","title":"Dudu"}],"isPublic":false}}}"""
        ) as kotlinx.serialization.json.JsonObject

        val liked = SyncMapper.likedTracks(sync)
        assertEquals(listOf("x:new", "58990486"), liked.map { it.id }) // newest first
        assertEquals(233_000L, liked[1].duration)
        assertTrue(SyncMapper.isLegacy(liked[1].id) && !SyncMapper.isLegacy(liked[0].id))
        assertTrue(liked[1].cover.toString().contains("resources.tidal.com/images/aa3d1b5c/3e8f"))
        assertEquals("Tarkan", (SyncMapper.savedItems(sync).single() as Artist).name)
        assertEquals(listOf("Dudu"), SyncMapper.history(sync).map { it.title })
        val (playlist, tracks) = SyncMapper.userPlaylists(sync).single()
        assertEquals("mono:p1" to 1, playlist.id to tracks.size)

        // Unliking removes only that record and keeps the rest of the library.
        val library = SyncMapper.libraryWith(sync, liked[0], add = false, now = 9)!!
        val after = kotlinx.serialization.json.JsonObject(sync + ("library" to library))
        assertEquals(listOf("58990486"), SyncMapper.likedTracks(after).map { it.id })
        assertEquals(1, SyncMapper.savedItems(after).size)
        // Liking writes a record the site can read back.
        val relike = kotlinx.serialization.json.JsonObject(after + ("library" to SyncMapper.libraryWith(after, liked[0], true, 10)!!))
        assertEquals("x:new", SyncMapper.likedTracks(relike).first().id)
        assertEquals(277_000L, SyncMapper.likedTracks(relike).first().duration)

        val history = SyncMapper.historyWith(sync, liked[1], now = 11)
        assertEquals(2, history.size)
        assertEquals("11", (history[0] as kotlinx.serialization.json.JsonObject)["timestamp"].toString())
    }

    @Test
    fun accountSignInErrors() = live {
        val account = AccountApi(okhttp3.OkHttpClient())
        val error = runCatching { account.signInWithEmail("nobody-echo-test@example.com", "wrong-password-1") }.exceptionOrNull()
        assertTrue(error is AccountApi.Rejected && error.message!!.contains("Invalid email or password"))
        assertNull(account.pollHandoff("a".repeat(40))) // nobody signed in with this code
    }

    @Test
    fun discordSignInGoesStraightToDiscord() = live {
        val url = AccountApi(okhttp3.OkHttpClient()).DiscordSignIn("b".repeat(40)).discordUrl()
        assertTrue(url, url.startsWith("https://discord.com/oauth2/authorize"))
    }

    @Test
    fun signedOutAsksToSignIn() = live {
        val ext = MonochromeExtension().apply { setSettings(MockedSettings()) }
        val track = ext.loadSearchFeed("tarkan").loadAll().tracks().first()
        assertTrue(runCatching { ext.likeItem(track, true) }.exceptionOrNull() is ClientException.LoginRequired)
        assertTrue(runCatching { ext.loadLibraryFeed() }.exceptionOrNull() is ClientException.LoginRequired)
        assertNull(ext.getMarkAsPlayedDuration(TrackDetails("monochrome", track, null, 0, 200_000)))
        assertTrue(!ext.isItemLiked(track))
    }

    @Test
    fun countryChartIsLocal() = live {
        val ext = MonochromeExtension().apply { setSettings(MockedSettings(mapOf("chart_country" to "TR"))) }
        val chart = ext.loadHomeFeed().let { it.getPagedData(it.tabs.firstOrNull()).pagedData.loadAll() }
            .first { it.id == "country" } as Shelf.Lists.Tracks
        println("${chart.title}: ${chart.list.size} matched, ${chart.list.take(5).map { "${it.title} – ${it.artists.firstOrNull()?.name}" }}")
        assertTrue(chart.title.startsWith("Top songs"))
        assertTrue(chart.list.size >= 12)
    }

    @Test
    fun searchLooksLikeSpotify() = live {
        val feed = extension.loadSearchFeed("tarkan")
        assertEquals(listOf("all", "songs", "artists", "albums", "playlists"), feed.tabs.map { it.id })
        val all = feed.getPagedData(feed.tabs.first()).pagedData.loadAll()
        println("All: ${all.map { it.title }}")
        assertEquals("Tarkan", ((all.first() as Shelf.Item).media as Artist).name) // top result
        assertTrue(all.any { it.id == "playlists" })
        val quick = extension.quickSearch("tark")
        println("Quick: ${quick.map { it.title }}")
        assertTrue(quick.isNotEmpty())
        val recent = MonochromeExtension().apply { setSettings(MockedSettings(mapOf("search_history" to "a,b,a"))) }
        assertEquals(listOf("a", "b"), recent.quickSearch("").map { it.title })
    }
}
