package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.common.clients.AlbumClient
import dev.brahmkshatriya.echo.common.clients.ArtistClient
import dev.brahmkshatriya.echo.common.clients.ExtensionClient
import dev.brahmkshatriya.echo.common.clients.HomeFeedClient
import dev.brahmkshatriya.echo.common.clients.RadioClient
import dev.brahmkshatriya.echo.common.clients.SearchFeedClient
import dev.brahmkshatriya.echo.common.clients.TrackClient
import dev.brahmkshatriya.echo.common.helpers.PagedData
import dev.brahmkshatriya.echo.common.helpers.WebViewClient
import dev.brahmkshatriya.echo.common.helpers.WebViewRequest
import dev.brahmkshatriya.echo.common.models.Album
import dev.brahmkshatriya.echo.common.models.Artist
import dev.brahmkshatriya.echo.common.models.EchoMediaItem
import dev.brahmkshatriya.echo.common.models.Feed
import dev.brahmkshatriya.echo.common.models.Feed.Companion.toFeed
import dev.brahmkshatriya.echo.common.models.NetworkRequest
import dev.brahmkshatriya.echo.common.models.Radio
import dev.brahmkshatriya.echo.common.models.Shelf
import dev.brahmkshatriya.echo.common.models.Streamable
import dev.brahmkshatriya.echo.common.models.Streamable.Media.Companion.toServerMedia
import dev.brahmkshatriya.echo.common.models.Tab
import dev.brahmkshatriya.echo.common.models.Track
import dev.brahmkshatriya.echo.common.providers.WebViewClientProvider
import dev.brahmkshatriya.echo.common.settings.Setting
import dev.brahmkshatriya.echo.common.settings.SettingList
import dev.brahmkshatriya.echo.common.settings.SettingTextInput
import dev.brahmkshatriya.echo.common.settings.Settings
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient

class MonochromeExtension : ExtensionClient, HomeFeedClient, SearchFeedClient, ArtistClient,
    AlbumClient, TrackClient, RadioClient, WebViewClientProvider {

    private val api = MonochromeApi(OkHttpClient())
    private lateinit var settings: Settings
    private var webViewClient: WebViewClient? = null

    // ── ExtensionClient ───────────────────────────────────────────────────────

    override suspend fun getSettingItems(): List<Setting> = listOf(
        SettingList(
            title = "Audio quality",
            key = KEY_QUALITY,
            summary = "Lossless is FLAC. Lower qualities use less data.",
            entryTitles = listOf("Lossless", "High", "Low"),
            entryValues = listOf("lossless", "high", "low"),
            defaultEntryIndex = 0,
        ),
        SettingTextInput(
            title = "Monochrome API key (optional)",
            key = KEY_API_KEY,
            summary = "Skips the quick check before playback. Monochrome supporters can get a key from " +
                    "the #🌐│api channel on Monochrome's Discord (discord.gg/bSC5EJYVgp). " +
                    "Your key stays on this device; never share it.",
        ),
    )

    override fun setSettings(settings: Settings) {
        this.settings = settings
    }

    override fun setWebViewClient(webViewClient: WebViewClient) {
        this.webViewClient = webViewClient
    }

    // ── Home ──────────────────────────────────────────────────────────────────

    override suspend fun loadHomeFeed(): Feed<Shelf> {
        val genres = runCatching { api.genres() }.getOrDefault(emptyList())
        val tabs = if (genres.isEmpty()) emptyList()
        else listOf(Tab(ALL_GENRES, "All")) + genres.map { Tab(it.id.toString(), it.name) }
        return Feed(tabs) { tab ->
            Feed.Data(PagedData.Single {
                val explore = api.explore(tab?.id ?: ALL_GENRES)
                listOfNotNull(
                    itemsShelf("new", "New releases", explore.newAlbums.map(Mapper::album)),
                    tracksShelf("tracks", "Popular tracks", explore.tracks.map(Mapper::track)),
                    itemsShelf("albums", "Popular albums", explore.albums.map(Mapper::album)),
                )
            })
        }
    }

    // ── Search ────────────────────────────────────────────────────────────────

    override suspend fun loadSearchFeed(query: String): Feed<Shelf> {
        if (query.isBlank()) return emptyList<Shelf>().toFeed()
        val result = api.search(query)
        return listOfNotNull(
            tracksShelf("tracks", "Songs", result.tracks.map(Mapper::track)),
            itemsShelf("artists", "Artists", result.artists.mapNotNull(Mapper::artist)),
            itemsShelf("albums", "Albums", result.releases.map(Mapper::album)),
        ).toFeed()
    }

    // ── Artist ────────────────────────────────────────────────────────────────

    // Echo asks for the item and then its feed; keep the last response to avoid a second fetch.
    @Volatile private var lastArtist: MArtist? = null
    @Volatile private var lastRelease: MRelease? = null

    private suspend fun artistProfile(id: String) =
        lastArtist?.takeIf { it.id == id } ?: api.artist(id).also { lastArtist = it }

    private suspend fun release(id: String) =
        lastRelease?.takeIf { it.id == id } ?: api.release(id).also { lastRelease = it }

    override suspend fun loadArtist(artist: Artist): Artist = Mapper.artist(artistProfile(artist.id))

    override suspend fun loadFeed(artist: Artist): Feed<Shelf> {
        val profile = artistProfile(artist.id)
        val similar = runCatching {
            api.similarArtists(artist.id, profile.displayName ?: profile.name)
        }.getOrDefault(emptyList())
        return listOfNotNull(
            tracksShelf("top", "Popular", profile.topTracks.map(Mapper::track)),
            itemsShelf("albums", "Albums", profile.albums.map(Mapper::album)),
            itemsShelf("singles", "Singles & EPs", profile.singles.map(Mapper::album)),
            itemsShelf("compilations", "Compilations", profile.compilations.map(Mapper::album)),
            itemsShelf("similar", "Fans also like", similar.mapNotNull(Mapper::artist)),
        ).toFeed()
    }

    // ── Album ─────────────────────────────────────────────────────────────────

    override suspend fun loadAlbum(album: Album): Album = Mapper.album(release(album.id))

    override suspend fun loadTracks(album: Album): Feed<Track> =
        release(album.id).tracks.map(Mapper::track).toFeed()

    override suspend fun loadFeed(album: Album): Feed<Shelf>? {
        val seeds = release(album.id).tracks.take(SEED_COUNT).map { it.id }
        if (seeds.isEmpty()) return null
        val related = runCatching { api.relatedAlbums(seeds) }.getOrDefault(emptyList())
        return listOfNotNull(itemsShelf("related", "More like this", related.map(Mapper::album))).toFeed()
    }

    // ── Radio ─────────────────────────────────────────────────────────────────

    override suspend fun radio(item: EchoMediaItem, context: EchoMediaItem?): Radio {
        val seeds = when (item) {
            is Track -> listOf(item.id)
            is Album -> release(item.id).tracks.take(SEED_COUNT).map { it.id }
            is Artist -> artistProfile(item.id).topTracks.take(SEED_COUNT).map { it.id }
            is Radio -> item.extras[SEEDS]?.split(",").orEmpty()
            else -> emptyList()
        }
        if (seeds.isEmpty()) error("No tracks to start a radio from")
        return Radio(
            id = "radio:${item.id}",
            title = "${item.title} Radio",
            cover = item.cover,
            extras = mapOf(SEEDS to seeds.joinToString(",")),
        )
    }

    override suspend fun loadRadio(radio: Radio): Radio = radio

    override suspend fun loadTracks(radio: Radio): Feed<Track> {
        val seeds = radio.extras[SEEDS]?.split(",").orEmpty()
        return api.radio(seeds).map(Mapper::track).toFeed()
    }

    // ── Track & playback ──────────────────────────────────────────────────────

    override suspend fun loadTrack(track: Track, isDownload: Boolean): Track = track

    override suspend fun loadFeed(track: Track): Feed<Shelf>? = null

    override suspend fun loadStreamableMedia(streamable: Streamable, isDownload: Boolean): Streamable.Media {
        val quality = settings.getString(KEY_QUALITY) ?: "lossless"
        var failedRid: String? = null
        // The API asks clients to report each link and retry with failed=rid, giving up after ~3 tries.
        repeat(3) {
            val play = withSession { api.play(streamable.id, quality, it, failedRid) }
            val url = api.resolve(play.url)
            val (ok, ms) = api.probe(url)
            play.rid?.let { rid -> api.report(rid, ok, ms, play.lossless == true) }
            if (ok) return url.toServerMedia()
            failedRid = play.rid ?: return@repeat
        }
        error("Monochrome couldn't find a working source for this track")
    }

    // ── Session ───────────────────────────────────────────────────────────────

    private val sessionLock = Mutex()

    /** Runs [block] with a session, renewing it once if Monochrome says it expired. */
    private suspend fun <T> withSession(block: suspend (String) -> T): T = try {
        block(session(forceNew = false))
    } catch (_: MonochromeApi.SessionRequired) {
        block(session(forceNew = true))
    }

    private suspend fun session(forceNew: Boolean): String = sessionLock.withLock {
        val now = System.currentTimeMillis() / 1000
        val saved = settings.getString(KEY_SESSION)
        val expires = settings.getString(KEY_SESSION_EXPIRES)?.toLongOrNull() ?: 0
        if (!forceNew && !saved.isNullOrBlank() && expires - RENEW_MARGIN_SECS > now) return saved

        val apiKey = settings.getString(KEY_API_KEY)?.trim()
        val created = try {
            if (!apiKey.isNullOrBlank()) api.createSession("key", apiKey)
            else api.createSession("token", turnstileToken())
        } catch (_: MonochromeApi.InvalidCredential) {
            error(
                if (!apiKey.isNullOrBlank()) "Your Monochrome API key is invalid or expired. " +
                        "Generate a new one in the #🌐│api channel on Monochrome's Discord."
                else "Monochrome's playback check failed. Try again in a moment."
            )
        }
        // An empty session means the backend isn't enforcing; check again in ~40 minutes.
        val newExpires = if (created.session.isEmpty()) now + RENEW_MARGIN_SECS + 600 else created.expires
        settings.putString(KEY_SESSION, created.session)
        settings.putString(KEY_SESSION_EXPIRES, newExpires.toString())
        created.session
    }

    /** Shows Monochrome's own check page in Echo's WebView; the user passes it, we read the token. */
    private suspend fun turnstileToken(): String {
        val client = webViewClient ?: error("Echo's WebView isn't available")
        return client.await(true, "Quick check before playback", ChallengeRequest).getOrThrow()
            ?.takeIf { it.isNotBlank() }
            ?: error("Monochrome's playback check didn't finish")
    }

    private object ChallengeRequest : WebViewRequest.Evaluate<String> {
        override val initialUrl =
            NetworkRequest(MonochromeApi.CHALLENGE_URL, mapOf("User-Agent" to MonochromeApi.USER_AGENT))

        // Stop once the check page asks for Turnstile: the page is parsed, so the JS runs in it.
        override val stopUrlRegex = Regex("""challenges\.cloudflare\.com/turnstile/v0/api\.js""")
        override val maxTimeout = 30_000L
        override val dontCache = true
        override val javascriptToEvaluateOnPageStart: String? = null

        // Turnstile writes its token into a hidden input once the check passes.
        override val javascriptToEvaluate = """
            async function() {
                for (let i = 0; i < 360; i++) {
                    const value = document.querySelector('[name="cf-turnstile-response"]')?.value;
                    if (value) return value;
                    await new Promise(resolve => setTimeout(resolve, 250));
                }
                throw new Error('The playback check timed out');
            }
        """.trimIndent()

        override suspend fun onStop(url: NetworkRequest, data: String?) = data
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private fun tracksShelf(id: String, title: String, tracks: List<Track>) =
        tracks.takeIf { it.isNotEmpty() }?.let { Shelf.Lists.Tracks(id, title, it) }

    private fun itemsShelf(id: String, title: String, items: List<EchoMediaItem>) =
        items.takeIf { it.isNotEmpty() }?.let { Shelf.Lists.Items(id, title, it) }

    companion object {
        private const val KEY_QUALITY = "quality"
        private const val KEY_API_KEY = "api_key"
        private const val KEY_SESSION = "session"
        private const val KEY_SESSION_EXPIRES = "session_expires"
        private const val RENEW_MARGIN_SECS = 30 * 60L
        private const val ALL_GENRES = "0"
        private const val SEEDS = "seeds"
        private const val SEED_COUNT = 5
    }
}
