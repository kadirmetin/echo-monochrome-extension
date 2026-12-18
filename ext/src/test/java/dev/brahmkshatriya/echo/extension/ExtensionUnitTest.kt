package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.common.models.Album
import dev.brahmkshatriya.echo.common.models.Artist
import dev.brahmkshatriya.echo.common.models.Feed.Companion.loadAll
import dev.brahmkshatriya.echo.common.models.Shelf
import dev.brahmkshatriya.echo.common.models.Track
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Hits the live Monochrome catalog (no session needed). Playback needs Echo's WebView, so it is tested on device.
class ExtensionUnitTest {
    private val extension = MonochromeExtension().apply { setSettings(MockedSettings()) }

    private fun <T> live(block: suspend () -> T): T = runBlocking { block() }

    private fun List<Shelf>.tracks() = filterIsInstance<Shelf.Lists.Tracks>().flatMap { it.list }
    private fun List<Shelf>.items() = filterIsInstance<Shelf.Lists.Items>().flatMap { it.list }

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
    fun blankSearchIsEmpty() = live {
        assertTrue(extension.loadSearchFeed(" ").loadAll().isEmpty())
    }
}
