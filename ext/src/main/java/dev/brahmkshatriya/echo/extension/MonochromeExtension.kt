package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.common.clients.AlbumClient
import dev.brahmkshatriya.echo.common.clients.ArtistClient
import dev.brahmkshatriya.echo.common.clients.ExtensionClient
import dev.brahmkshatriya.echo.common.clients.HomeFeedClient
import dev.brahmkshatriya.echo.common.clients.LibraryFeedClient
import dev.brahmkshatriya.echo.common.clients.LikeClient
import dev.brahmkshatriya.echo.common.clients.LoginClient
import dev.brahmkshatriya.echo.common.clients.PlaylistClient
import dev.brahmkshatriya.echo.common.clients.QuickSearchClient
import dev.brahmkshatriya.echo.common.clients.RadioClient
import dev.brahmkshatriya.echo.common.clients.SaveClient
import dev.brahmkshatriya.echo.common.clients.SearchFeedClient
import dev.brahmkshatriya.echo.common.clients.TrackClient
import dev.brahmkshatriya.echo.common.clients.TrackerMarkClient
import dev.brahmkshatriya.echo.common.helpers.ClientException
import dev.brahmkshatriya.echo.common.helpers.Page
import dev.brahmkshatriya.echo.common.helpers.PagedData
import dev.brahmkshatriya.echo.common.helpers.WebViewClient
import dev.brahmkshatriya.echo.common.helpers.WebViewRequest
import dev.brahmkshatriya.echo.common.models.Album
import dev.brahmkshatriya.echo.common.models.Artist
import dev.brahmkshatriya.echo.common.models.EchoMediaItem
import dev.brahmkshatriya.echo.common.models.Feed
import dev.brahmkshatriya.echo.common.models.Feed.Companion.toFeed
import dev.brahmkshatriya.echo.common.models.NetworkRequest
import dev.brahmkshatriya.echo.common.models.Playlist
import dev.brahmkshatriya.echo.common.models.QuickSearchItem
import dev.brahmkshatriya.echo.common.models.Radio
import dev.brahmkshatriya.echo.common.models.Shelf
import dev.brahmkshatriya.echo.common.models.Streamable
import dev.brahmkshatriya.echo.common.models.Streamable.Media.Companion.toServerMedia
import dev.brahmkshatriya.echo.common.models.Tab
import dev.brahmkshatriya.echo.common.models.Track
import dev.brahmkshatriya.echo.common.models.TrackDetails
import dev.brahmkshatriya.echo.common.models.User
import dev.brahmkshatriya.echo.common.providers.WebViewClientProvider
import dev.brahmkshatriya.echo.common.settings.Setting
import dev.brahmkshatriya.echo.common.settings.SettingList
import dev.brahmkshatriya.echo.common.settings.SettingMultipleChoice
import dev.brahmkshatriya.echo.common.settings.SettingTextInput
import dev.brahmkshatriya.echo.common.settings.Settings
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

class MonochromeExtension : ExtensionClient, HomeFeedClient, SearchFeedClient, ArtistClient,
    QuickSearchClient, AlbumClient, TrackClient, RadioClient, PlaylistClient, TrackerMarkClient, LibraryFeedClient, LikeClient,
    SaveClient, LoginClient.WebView, LoginClient.CustomInput, WebViewClientProvider {

    private val http = OkHttpClient()
    private val api = MonochromeApi(http)
    private val deezer = DeezerApi(http)
    private val apple = AppleCharts(http)
    private lateinit var settings: Settings
    private var webViewClient: WebViewClient? = null

    // ── ExtensionClient ───────────────────────────────────────────────────────

    override suspend fun getSettingItems(): List<Setting> = listOf(
        // Stores what's hidden, so sections added in updates show up for everyone.
        SettingMultipleChoice(
            title = "Hide from home",
            key = KEY_HIDDEN_SECTIONS,
            summary = "Sections to leave off the home page.",
            entryTitles = HOME_SECTIONS.values.toList(),
            entryValues = HOME_SECTIONS.keys.toList(),
            defaultEntryIndices = emptySet(),
        ),
        SettingList(
            title = "Chart country",
            key = KEY_CHART_COUNTRY,
            summary = "Whose top songs the home page shows.",
            entryTitles = listOf("Where I am") + CHART_COUNTRIES.map(::countryName),
            entryValues = listOf(AUTO) + CHART_COUNTRIES,
            defaultEntryIndex = 0,
        ),
        SettingTextInput(
            title = "Blocked artists",
            key = KEY_BLOCKED_ARTISTS,
            summary = "Comma-separated artist names to hide from home, search, radio and recommendations.",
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
        // Earlier builds kept the library on the device; it now lives in the Monochrome account.
        OLD_LOCAL_KEYS.forEach { settings.putString(it, null) }
    }

    override fun setWebViewClient(webViewClient: WebViewClient) {
        this.webViewClient = webViewClient
    }

    // ── Genres & charts (cached; empty if unreachable) ────────────────────────

    private var genres: List<MGenre>? = null
    private var deezerGenres: Map<Int, DzGenre>? = null

    private suspend fun genres() = genres ?: runCatching { api.genres() }
        .getOrDefault(emptyList()).also { if (it.isNotEmpty()) genres = it }

    /** Deezer's genres, named in the device language and with pictures. */
    private suspend fun deezerGenres() = deezerGenres ?: runCatching {
        deezer.genres(Locale.getDefault().toLanguageTag()).associateBy { it.id }
    }.getOrDefault(emptyMap()).also { if (it.isNotEmpty()) deezerGenres = it }

    // Genres Deezer has no picture for are audiobooks and regional ones; they'd be bare tiles.
    private suspend fun visibleGenres(deezer: Map<Int, DzGenre>) =
        genres().filter { deezer.isEmpty() || deezer[it.id]?.picture != null }

    private fun genreName(genre: MGenre, deezer: Map<Int, DzGenre>) =
        deezer[genre.id]?.name ?: GENRE_FALLBACK[genre.id] ?: genre.name

    @Volatile private var ipCountry: String? = null

    /** ISO code of the chart country: the setting, else where the user is (by IP), else the device region. */
    private suspend fun chartCountry(): String {
        settings.getString(KEY_CHART_COUNTRY)?.takeIf { it != AUTO }?.let { return it }
        ipCountry?.let { return it }
        return runCatching { deezer.country() }.getOrNull()?.takeIf { it.length == 2 }?.also { ipCountry = it }
            ?: Locale.getDefault().country.takeIf { it.length == 2 } ?: "US"
    }

    private fun countryName(code: String) = Locale("", code).getDisplayCountry(Locale.getDefault())

    // ── Home ──────────────────────────────────────────────────────────────────

    override suspend fun loadHomeFeed(): Feed<Shelf> {
        val on = HOME_SECTIONS.keys - settings.getStringSet(KEY_HIDDEN_SECTIONS).orEmpty()
        val names = if ("genres" in on) deezerGenres() else emptyMap()
        val genres = if ("genres" in on) visibleGenres(names) else emptyList()
        val tabs = if (genres.isEmpty()) emptyList()
        else listOf(Tab(ALL_GENRES, names[0]?.name ?: "All")) + genres.map { Tab(it.id.toString(), genreName(it, names)) }
        return Feed(tabs) { tab ->
            val genre = tab?.id ?: ALL_GENRES
            Feed.Data(PagedData.Single { if (genre == ALL_GENRES) mainShelves(on) else genreShelves(genre, on) })
        }
    }

    /** Kept short on purpose: quick picks, the country chart, playlists and new releases. */
    private suspend fun mainShelves(on: Set<String>): List<Shelf> = coroutineScope {
        val chart = async { if ("country" in on) countryChartShelf() else null }
        val playlists = async { if ("playlists" in on) playlistsShelf(ALL_GENRES) else null }
        val newReleases = async {
            if ("new" !in on) null
            else runCatching { api.explore(ALL_GENRES) }.getOrNull()
                ?.let { itemsShelf("new", "New releases", it.newAlbums.map(Mapper::album)) }
        }
        listOfNotNull(
            if ("history" in on) quickPicks(runCatching { history() }.getOrDefault(emptyList())) else null,
            chart.await(), playlists.await(), newReleases.await(),
        )
    }

    private suspend fun genreShelves(genre: String, on: Set<String>): List<Shelf> = coroutineScope {
        val playlists = async { if ("playlists" in on) playlistsShelf(genre) else null }
        val explore = api.explore(genre)
        listOfNotNull(
            itemsShelf("new", "New releases", explore.newAlbums.map(Mapper::album)),
            tracksShelf("tracks", "Popular tracks", explore.tracks.map(Mapper::track)),
            playlists.await(),
            itemsShelf("albums", "Popular albums", explore.albums.map(Mapper::album)),
        ).filter { it.id in on }
    }

    private suspend fun countryChartShelf(): Shelf? = runCatching {
        val country = chartCountry()
        val songs = apple.topSongs(country, CHART_SIZE)
        tracksShelf("country", "Top songs · ${countryName(country)}", matchAll(songs.map { Lookup("am:${it.id}", it.name, it.artistName, null) }))
    }.getOrNull()

    private suspend fun playlistsShelf(genre: String): Shelf? {
        val playlists = runCatching { deezer.chartPlaylists(genre) }.getOrDefault(emptyList())
        return itemsShelf("playlists", "Playlists", playlists.map(Mapper::playlist))
    }

    /** A 6-tile grid like Spotify's: mixes of the artists played most, then recent tracks. */
    private fun quickPicks(history: List<Track>): Shelf? {
        // Artists played most, most recent first on ties.
        val topArtists = history.mapNotNull { it.artists.firstOrNull() }.groupBy { it.id }.values
            .sortedByDescending { it.size }.map { it.first() }
        val mixes = topArtists.take(MIX_COUNT).map { artist ->
            val tracks = history.filter { track -> track.artists.any { it.id == artist.id } }
            Radio(
                id = "mix:${artist.id}",
                title = "${artist.name} Mix",
                cover = tracks.first().cover,
                extras = mapOf(SEEDS to tracks.take(SEED_COUNT).joinToString(",") { it.id }),
            )
        }
        val picks = (mixes + history).take(QUICK_PICKS)
        return itemsShelf("history", "Jump back in", picks)?.copy(type = Shelf.Lists.Type.Grid, more = null)
    }

    // ── Monochrome account: likes, saves and history need one, as on monochrome.st ──

    private val account = AccountApi(http)
    @Volatile private var user: User? = null
    private val token get() = user?.extras?.get(KEY_TOKEN)

    // The account's /api/sync data, kept until it changes.
    @Volatile private var synced: JsonObject? = null

    override fun setLoginUser(user: User?) {
        this.user = user
        synced = null
    }

    override suspend fun getCurrentUser(): User? = user?.copy(extras = emptyMap())

    override val forms = listOf(
        LoginClient.Form(
            key = "email", label = "Email", icon = LoginClient.InputField.Type.Email,
            inputFields = listOf(
                LoginClient.InputField(LoginClient.InputField.Type.Email, "email", "Email", true),
                LoginClient.InputField(LoginClient.InputField.Type.Password, "password", "Password", true),
            ),
        )
    )

    override suspend fun onLogin(key: String, data: Map<String, String?>): List<User> =
        listOf(userFor(account.signInWithEmail(data["email"].orEmpty().trim(), data["password"].orEmpty())))

    // Discord: Monochrome's desktop sign-in, opened in Echo's WebView. A new handoff code each time.
    override val webViewRequest: WebViewRequest<List<User>>
        get() = DiscordLogin((1..40).map { HANDOFF_CHARS[random.nextInt(HANDOFF_CHARS.length)] }.joinToString(""))

    private val random = SecureRandom()

    private inner class DiscordLogin(handoff: String) : WebViewRequest.Cookie<List<User>> {
        private val signIn = account.DiscordSignIn(handoff)

        // Echo reads this on the main thread, so the requests run on IO.
        override val initialUrl by lazy { NetworkRequest(runBlocking(Dispatchers.IO) { signIn.discordUrl() }) }
        // Discord sends the browser back here with its answer.
        override val stopUrlRegex = Regex("""api\.monochrome\.st/api/auth/callback/""")
        override val maxTimeout = 10 * 60_000L
        override val dontCache = true

        override suspend fun onStop(url: NetworkRequest, cookie: String): List<User> {
            withContext(Dispatchers.IO) { signIn.finish(url.url) }
            repeat(40) {
                account.pollHandoff(signIn.handoff)?.let { return listOf(userFor(it)) }
                delay(750)
            }
            error("Discord sign-in didn't finish. Try again.")
        }
    }

    private suspend fun userFor(token: String): User {
        val me = account.me(token)
        val info = me["user"] as? JsonObject ?: me
        return User(
            id = info.str("id") ?: error("Monochrome didn't return the account"),
            name = info.str("name") ?: info.str("email") ?: "Monochrome",
            cover = Mapper.image(info.str("image"), crop = true),
            subtitle = info.str("email"),
            extras = mapOf(KEY_TOKEN to token),
        )
    }

    /** The signed-in account's data, or null when signed out. */
    private suspend fun synced(fresh: Boolean = false): JsonObject? {
        val token = token ?: return null
        if (!fresh) synced?.let { return it }
        return try {
            account.sync(token).also { synced = it }
        } catch (_: AccountApi.Expired) {
            throw ClientException.Unauthorized(user!!.id)
        }
    }

    private val syncLock = Mutex()

    /** Read-modify-write of one /api/sync field. Asks Echo to sign in when signed out. */
    private suspend fun syncWrite(fields: (JsonObject, Long) -> Pair<String, JsonElement>?) {
        val token = token ?: throw ClientException.LoginRequired()
        syncLock.withLock {
            val (field, value) = fields(synced(fresh = true)!!, System.currentTimeMillis())
                ?: throw ClientException.NotSupported("Saving this to Monochrome")
            account.updateSync(token, JsonObject(mapOf(field to value)))
            synced = null
        }
    }

    private suspend fun history(): List<Track> = synced()?.let(SyncMapper::history).orEmpty()
    private suspend fun likedTracks(): List<Track> = synced()?.let(SyncMapper::likedTracks).orEmpty()
    private suspend fun savedItems(): List<EchoMediaItem> = synced()?.let(SyncMapper::savedItems).orEmpty()
    private suspend fun userPlaylists() = synced()?.let(SyncMapper::userPlaylists).orEmpty()

    // ── Listening history (TrackerMarkClient; Echo calls it for this extension's tracks) ──

    // Only signed in: null means Echo never reports the play.
    override suspend fun getMarkAsPlayedDuration(details: TrackDetails): Long? =
        if (token == null) null else details.totalDuration?.let { minOf(MARK_PLAYED_MS, it / 2) } ?: MARK_PLAYED_MS

    override suspend fun onMarkAsPlayed(details: TrackDetails) =
        syncWrite { sync, now -> "history" to SyncMapper.historyWith(sync, details.track, now) }

    override suspend fun onTrackChanged(details: TrackDetails?) {}
    override suspend fun onPlayingStateChanged(details: TrackDetails?, isPlaying: Boolean) {}

    // ── Library: liked songs, your playlists, saved albums and artists ─────────

    override suspend fun likeItem(item: EchoMediaItem, shouldLike: Boolean) {
        if (item !is Track) throw ClientException.NotSupported("Liking ${item::class.simpleName}")
        saveToLibrary(item, shouldLike)
    }

    override suspend fun isItemLiked(item: EchoMediaItem) = likedTracks().any { it.id == item.id }

    // Saving a song means liking it, so the library has one list of songs (as on monochrome.st).
    override suspend fun saveToLibrary(item: EchoMediaItem, shouldSave: Boolean) =
        syncWrite { sync, now -> SyncMapper.libraryWith(sync, item, shouldSave, now)?.let { "library" to it } }

    override suspend fun isItemSaved(item: EchoMediaItem) =
        if (item is Track) isItemLiked(item) else savedItems().any { it.id == item.id }

    private suspend fun likedSongs(): Playlist {
        val liked = likedTracks()
        return Playlist(
            id = LIKED_ID,
            title = "Liked Songs",
            isEditable = false,
            cover = liked.firstOrNull()?.cover,
            trackCount = liked.size.toLong(),
            duration = liked.sumOf { it.duration ?: 0 },
            subtitle = if (liked.size == 1) "1 song" else "${liked.size} songs",
            isSaveable = false,
            isShareable = false,
        )
    }

    override suspend fun loadLibraryFeed(): Feed<Shelf> {
        val tabs = listOf(Tab("all", "All"), Tab("playlists", "Playlists"), Tab("albums", "Albums"), Tab("artists", "Artists"))
        if (token == null) throw ClientException.LoginRequired()
        return Feed(tabs) { tab ->
            Feed.Data(PagedData.Single {
                synced = null // pick up changes made on monochrome.st
                val saved = savedItems()
                val playlists = listOf(likedSongs()) + userPlaylists().map { it.first } + saved.filterIsInstance<Playlist>()
                when (tab?.id) {
                    "playlists" -> playlists
                    "albums" -> saved.filterIsInstance<Album>()
                    "artists" -> saved.filterIsInstance<Artist>()
                    else -> playlists + saved.filterNot { it is Playlist }
                }.map { Shelf.Item(it) }
            })
        }
    }

    /** Tracks of Liked Songs or one of your monochrome.st playlists; null for other playlists. */
    private suspend fun ownTracks(playlist: Playlist): List<Track>? = when {
        playlist.id == LIKED_ID -> likedTracks()
        playlist.id.startsWith(SyncMapper.PLAYLIST_PREFIX) ->
            userPlaylists().firstOrNull { it.first.id == playlist.id }?.second ?: throw MonochromeApi.NotAvailable()
        else -> null
    }

    // ── Search ────────────────────────────────────────────────────────────────

    override suspend fun loadSearchFeed(query: String): Feed<Shelf> {
        if (query.isBlank()) return browseShelves().toFeed()
        val tabs = SEARCH_TABS.map { (id, title) -> Tab(id, title) }
        return Feed(tabs) { tab -> Feed.Data(PagedData.Single { searchShelves(query, tab?.id ?: "all") }) }
    }

    // As the user types: the best artists, songs and albums. Empty box: recent searches, which Echo keeps.
    override suspend fun quickSearch(query: String): List<QuickSearchItem> {
        if (query.isBlank()) return recentSearches().map { QuickSearchItem.Query(it, searched = true) }
        // Echo asks on every keystroke and shows whichever answer lands last, so every pending call
        // answers for the newest text, one at a time.
        latestQuick = query
        delay(QUICK_DEBOUNCE_MS)
        return quickLock.withLock {
            val newest = latestQuick
            lastQuick?.takeIf { it.first == newest }?.second ?: quickResults(newest).also { lastQuick = newest to it }
        }
    }

    @Volatile private var latestQuick = ""
    @Volatile private var lastQuick: Pair<String, List<QuickSearchItem>>? = null
    private val quickLock = Mutex()

    private suspend fun quickResults(query: String): List<QuickSearchItem> {
        val result = api.search(query, limit = QUICK_LIMIT)
        val items = result.artists.mapNotNull(Mapper::artist).take(2) +
                result.tracks.map(Mapper::track).take(4) + result.releases.map(Mapper::album).take(2)
        return items.unblocked().map { QuickSearchItem.Media(it, searched = false) }
    }

    override suspend fun deleteQuickSearch(item: QuickSearchItem) {
        settings.putString(KEY_ECHO_SEARCH_HISTORY, recentSearches().filter { it != item.title }.joinToString(","))
    }

    private fun recentSearches() = settings.getString(KEY_ECHO_SEARCH_HISTORY).orEmpty()
        .split(",").filter { it.isNotBlank() }.distinct().take(RECENT_SEARCHES)

    /** Like Spotify: a top result, a few songs, then artists, albums and playlists; each also has its own tab. */
    private suspend fun searchShelves(query: String, tab: String): List<Shelf> = coroutineScope {
        val playlists = async {
            if (tab != "all" && tab != "playlists") emptyList()
            else runCatching { deezer.searchPlaylists(query) }.getOrDefault(emptyList()).map(Mapper::playlist)
        }
        val result = if (tab == "playlists") MSearch() else api.search(query)
        val tracks = result.tracks.map(Mapper::track).unblocked()
        val artists = result.artists.mapNotNull(Mapper::artist).unblocked()
        val albums = result.releases.map(Mapper::album).unblocked()
        when (tab) {
            "songs" -> listOfNotNull(tracksShelf("songs", "Songs", tracks))
            "artists" -> artists.map { Shelf.Item(it) }
            "albums" -> albums.map { Shelf.Item(it) }
            "playlists" -> playlists.await().map { Shelf.Item(it) }
            else -> {
                // An artist named exactly like the query wins, as on Spotify; else the best song.
                val top = artists.firstOrNull { it.name.equals(query.trim(), ignoreCase = true) } ?: tracks.firstOrNull()
                listOfNotNull(
                    top?.let { Shelf.Item(it) },
                    tracksShelf("songs", "Songs", tracks.filter { it != top }, shown = SEARCH_SONGS_SHOWN),
                    itemsShelf("artists", "Artists", artists.filter { it != top }),
                    itemsShelf("albums", "Albums", albums),
                    itemsShelf("playlists", "Playlists", playlists.await()),
                )
            }
        }
    }

    /** "Browse all" tiles before the user types, colored like Spotify's. */
    private suspend fun browseShelves(): List<Shelf> {
        val deezer = deezerGenres()
        val categories = visibleGenres(deezer).ifEmpty { return emptyList() }.mapIndexed { i, genre ->
            Shelf.Category(
                id = "genre:${genre.id}",
                title = genreName(genre, deezer),
                image = Mapper.image(deezer[genre.id]?.picture),
                backgroundColor = TILE_COLORS[i % TILE_COLORS.size],
                feed = Feed(emptyList()) { Feed.Data(PagedData.Single { genreShelves(genre.id.toString(), HOME_SECTIONS.keys) }) },
            )
        }
        return listOf(
            Shelf.Lists.Categories("genres", "Browse all", categories, type = Shelf.Lists.Type.Grid, more = categories.toFeed<Shelf>())
        )
    }

    // ── Artist ────────────────────────────────────────────────────────────────

    // Echo asks for the item and then its feed; keep the last response to avoid a second fetch.
    @Volatile private var lastArtist: MArtist? = null
    @Volatile private var lastRelease: MRelease? = null

    private suspend fun artistProfile(id: String) =
        lastArtist?.takeIf { it.id == id } ?: api.artist(id).also { lastArtist = it }

    private suspend fun release(id: String) =
        lastRelease?.takeIf { it.id == id } ?: api.release(id).also { lastRelease = it }

    override suspend fun loadArtist(artist: Artist): Artist {
        val id = if (!SyncMapper.isLegacy(artist.id)) artist.id
        else api.search(artist.name).artists.firstOrNull { (it.displayName ?: it.name).equals(artist.name, true) }
            ?.let { it.artistId ?: it.id } ?: throw MonochromeApi.NotAvailable()
        return Mapper.artist(artistProfile(id))
    }

    override suspend fun loadFeed(artist: Artist): Feed<Shelf> {
        val profile = artistProfile(artist.id)
        val top = profile.topTracks.map(Mapper::track).unblocked()
        val similar = runCatching {
            api.similarArtists(artist.id, profile.displayName ?: profile.name)
        }.getOrDefault(emptyList())
        val shelves = listOfNotNull(
            tracksShelf("top", "Popular", top, shown = POPULAR_SHOWN),
            itemsShelf("albums", "Albums", profile.albums.map(Mapper::album)),
            itemsShelf("singles", "Singles & EPs", profile.singles.map(Mapper::album)),
            itemsShelf("compilations", "Compilations", profile.compilations.map(Mapper::album)),
            itemsShelf("similar", "Fans also like", similar.mapNotNull(Mapper::artist)),
        )
        val buttons = Feed.Buttons(showPlayAndShuffle = true, customTrackList = top).takeIf { top.isNotEmpty() }
        return Feed(emptyList()) { Feed.Data(PagedData.Single { shelves }, buttons) }
    }

    // ── Album ─────────────────────────────────────────────────────────────────

    override suspend fun loadAlbum(album: Album): Album {
        val id = if (!SyncMapper.isLegacy(album.id)) album.id
        else api.search("${album.artists.firstOrNull()?.name.orEmpty()} ${album.title}").releases
            .firstOrNull { it.title.equals(album.title, true) }?.id ?: throw MonochromeApi.NotAvailable()
        return Mapper.album(release(id))
    }

    override suspend fun loadTracks(album: Album): Feed<Track> =
        release(album.id).tracks.map(Mapper::track).toFeed()

    override suspend fun loadFeed(album: Album): Feed<Shelf>? = coroutineScope {
        val release = release(album.id)
        val seeds = release.tracks.take(SEED_COUNT).map { it.id }
        val related = async { if (seeds.isEmpty()) emptyList() else runCatching { api.relatedAlbums(seeds) }.getOrDefault(emptyList()) }
        val artistId = release.artists.firstOrNull()?.let { it.artistId ?: it.id }
        val artist = artistId?.let { runCatching { api.artist(it) }.getOrNull() }
        listOfNotNull(
            artist?.let {
                val others = (it.albums + it.singles).filter { other -> other.id != album.id }
                itemsShelf("artist", "More by ${it.displayName ?: it.name}", others.map(Mapper::album))
            },
            itemsShelf("related", "More like this", related.await().map(Mapper::album)),
        ).takeIf { it.isNotEmpty() }?.toFeed()
    }

    // ── Playlists (Deezer editorial, matched to Monochrome) ───────────────────

    private fun deezerId(playlist: Playlist) = playlist.id.removePrefix(Mapper.DEEZER_PREFIX)

    override suspend fun loadPlaylist(playlist: Playlist): Playlist = when {
        playlist.id == LIKED_ID -> likedSongs()
        playlist.id.startsWith(SyncMapper.PLAYLIST_PREFIX) ->
            userPlaylists().firstOrNull { it.first.id == playlist.id }?.first ?: throw MonochromeApi.NotAvailable()
        else -> Mapper.playlist(deezer.playlist(deezerId(playlist)))
    }

    override suspend fun loadTracks(playlist: Playlist): Feed<Track> =
        ownTracks(playlist)?.toFeed() ?: PagedData.Continuous { continuation ->
        val index = continuation?.toIntOrNull() ?: 0
        val page = deezer.playlistTracks(deezerId(playlist), index, PAGE_SIZE)
        val next = (index + page.data.size).toString().takeIf { page.next != null && page.data.isNotEmpty() }
        Page(matchAll(page.data.map { it.lookup() }), next)
    }.toFeed()

    override suspend fun loadFeed(playlist: Playlist): Feed<Shelf>? = null

    /** A track from another service to look up in Monochrome's catalog; [key] identifies it there. */
    private data class Lookup(val key: String, val title: String, val artist: String, val isrc: String?)

    private fun DzTrack.lookup() = Lookup("dz:$id", titleShort ?: title, artist.name, isrc)

    // Lookup key → Monochrome track. Misses aren't kept, so they're retried next time.
    private val matched = ConcurrentHashMap<String, Track>()

    private suspend fun match(item: Lookup): Track? = matched[item.key]
        ?: find(item.title, item.artist, item.isrc)?.also { matched[item.key] = it }

    /** Finds a track in Monochrome's catalog: same ISRC, else same title and lead artist. */
    private suspend fun find(title: String, artist: String, isrc: String?): Track? {
        // "BLOK3 & Poizi", "A feat. B" → "BLOK3", "A"
        val lead = artist.split(" & ", ", ", " feat. ", " ft. ", " x ", " X ").first().trim()
        val found = runCatching { api.searchTracks("$lead $title", limit = 10) }.getOrNull() ?: return null
        val byLead = found.filter { candidate -> candidate.artists.any { (it.displayName ?: it.name).equals(lead, ignoreCase = true) } }
        // Same title beats a longer one ("Song" over "Song (Remix)").
        val hit = found.firstOrNull { isrc != null && it.isrc.equals(isrc, ignoreCase = true) }
            ?: byLead.firstOrNull { it.title.equals(title, ignoreCase = true) }
            ?: byLead.firstOrNull { it.title.startsWith(title, ignoreCase = true) }
        return hit?.let(Mapper::track)
    }

    private suspend fun matchAll(tracks: List<Lookup>): List<Track> = coroutineScope {
        val gate = Semaphore(MATCH_PARALLELISM)
        tracks.map { async { gate.withPermit { match(it) } } }.awaitAll()
            .filterNotNull().distinctBy { it.id }.unblocked()
    }

    // ── Radio ─────────────────────────────────────────────────────────────────

    override suspend fun radio(item: EchoMediaItem, context: EchoMediaItem?): Radio {
        val seeds = when (item) {
            is Track -> listOf(item.id)
            is Album -> release(item.id).tracks.take(SEED_COUNT).map { it.id }
            is Artist -> artistProfile(item.id).topTracks.take(SEED_COUNT).map { it.id }
            is Playlist -> ownTracks(item)?.filterNot { SyncMapper.isLegacy(it.id) }?.take(SEED_COUNT)?.map { it.id }
                ?: matchAll(deezer.playlistTracks(deezerId(item), 0, SEED_COUNT * 2).data.map { it.lookup() }).take(SEED_COUNT).map { it.id }
            is Radio -> item.extras[SEEDS]?.split(",").orEmpty()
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
        return api.radio(seeds).map(Mapper::track).unblocked().toFeed()
    }

    // ── Track & playback ──────────────────────────────────────────────────────

    // Records from older Monochrome accounts carry TIDAL IDs; find the same track in today's catalog.
    override suspend fun loadTrack(track: Track, isDownload: Boolean): Track =
        if (!SyncMapper.isLegacy(track.id)) track
        else find(track.title, track.artists.firstOrNull()?.name.orEmpty(), track.isrc) ?: throw MonochromeApi.NotAvailable()

    override suspend fun loadFeed(track: Track): Feed<Shelf> {
        val artist = track.artists.firstOrNull()
        // Similar tracks come from the slow radio endpoint, so they load as the second page.
        return PagedData.Concat<Shelf>(
            PagedData.Single {
                coroutineScope {
                    val similar = async { artist?.let { runCatching { api.similarArtists(it.id, it.name) }.getOrNull() }.orEmpty() }
                    val profile = artist?.let { runCatching { api.artist(it.id) }.getOrNull() }
                    listOfNotNull(
                        profile?.let {
                            val others = it.topTracks.map(Mapper::track).filter { other -> other.id != track.id }
                            tracksShelf("artist_top", "Popular by ${artist.name}", others, shown = POPULAR_SHOWN)
                        },
                        itemsShelf("similar", "Fans also like", similar.await().mapNotNull(Mapper::artist)),
                    )
                }
            },
            PagedData.Single {
                val tracks = runCatching { api.radio(listOf(track.id), CHART_SIZE) }.getOrDefault(emptyList())
                listOfNotNull(tracksShelf("radio", "More like this", tracks.map(Mapper::track).filter { it.id != track.id }))
            },
        ).toFeed()
    }

    override suspend fun loadStreamableMedia(streamable: Streamable, isDownload: Boolean): Streamable.Media {
        // Echo picks the quality (Stream Quality settings). The API says a track missing in one quality
        // may exist in a lower one, so fall back down the list.
        val qualities = Mapper.QUALITIES.map { it.first }
        for (quality in qualities.dropWhile { it != streamable.extras[Mapper.QUALITY] }.ifEmpty { qualities }) {
            try {
                return media(streamable.id, quality)
            } catch (_: MonochromeApi.NotAvailable) {
            }
        }
        throw MonochromeApi.NotAvailable()
    }

    private suspend fun media(id: String, quality: String): Streamable.Media {
        var failedRid: String? = null
        // The API asks clients to report each link and retry with failed=rid, giving up after ~3 tries.
        repeat(3) {
            val play = withSession { api.play(id, quality, it, failedRid) }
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

    /** A track list showing the first [shown]; the rest are behind "more". */
    private fun tracksShelf(id: String, title: String, tracks: List<Track>, shown: Int = Int.MAX_VALUE) =
        tracks.unblocked().takeIf { it.isNotEmpty() }?.let {
            Shelf.Lists.Tracks(id, title, it.take(shown), more = it.moreFeed().takeIf { _ -> it.size > shown })
        }

    private fun itemsShelf(id: String, title: String, items: List<EchoMediaItem>) =
        items.unblocked().takeIf { it.isNotEmpty() }?.let {
            Shelf.Lists.Items(id, title, it, more = it.moreFeed().takeIf { _ -> it.size > MORE_AFTER })
        }

    private fun List<EchoMediaItem>.moreFeed() = map { Shelf.Item(it) }.toFeed<Shelf>()

    /** Drops items by an artist named in the "Blocked artists" setting (case-insensitive). */
    private fun <T : EchoMediaItem> List<T>.unblocked(): List<T> {
        val blocked = settings.getString(KEY_BLOCKED_ARTISTS).orEmpty().split(",")
            .map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        if (blocked.isEmpty()) return this
        return filterNot { item ->
            val artists = when (item) {
                is Artist -> listOf(item)
                is Track -> item.artists
                is Album -> item.artists
                else -> emptyList()
            }
            artists.any { it.name.lowercase() in blocked }
        }
    }

    companion object {
        private const val KEY_HIDDEN_SECTIONS = "hidden_home_sections"
        private const val KEY_BLOCKED_ARTISTS = "blocked_artists"
        private const val LIKED_ID = "lib:liked"
        private const val KEY_TOKEN = "token"
        private val OLD_LOCAL_KEYS = listOf("history", "liked_songs", "saved_items")
        private const val KEY_CHART_COUNTRY = "chart_country"
        private val SEARCH_TABS = listOf("all" to "All", "songs" to "Songs", "artists" to "Artists", "albums" to "Albums", "playlists" to "Playlists")
        private const val SEARCH_SONGS_SHOWN = 4
        private const val QUICK_LIMIT = 8
        private const val QUICK_DEBOUNCE_MS = 250L
        private const val RECENT_SEARCHES = 5
        // Echo stores recent searches here, in this extension's settings.
        private const val KEY_ECHO_SEARCH_HISTORY = "search_history"
        private val TILE_COLORS = listOf(
            "#E13300", "#1E3264", "#8400E7", "#E8115B", "#148A08", "#BA5D07", "#509BF5", "#AF2896", "#27856A", "#F59B23",
        )
        private const val AUTO = "auto"
        // Apple Music storefronts with a chart; the home page defaults to where the user is.
        private val CHART_COUNTRIES = listOf(
            "AE", "AR", "AT", "AU", "BE", "BR", "CA", "CH", "CL", "CO", "CZ", "DE", "DK", "EG", "ES", "FI", "FR", "GB",
            "GR", "HU", "ID", "IE", "IL", "IN", "IT", "JP", "KR", "MX", "MY", "NG", "NL", "NO", "NZ", "PH", "PL", "PT",
            "RO", "SA", "SE", "SG", "TH", "TR", "TW", "UA", "US", "VN", "ZA",
        )
        private const val HANDOFF_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789"
        // Keys match the shelf IDs and section checks in the home feed.
        private val HOME_SECTIONS = linkedMapOf(
            "genres" to "Genre tabs",
            "history" to "Jump back in (from what you play)",
            "country" to "Country chart",
            "new" to "New releases",
            "playlists" to "Playlists",
            "tracks" to "Popular tracks (genre tabs)",
            "albums" to "Popular albums (genre tabs)",
        )
        private const val KEY_API_KEY = "api_key"
        private const val KEY_SESSION = "session"
        private const val KEY_SESSION_EXPIRES = "session_expires"
        private const val RENEW_MARGIN_SECS = 30 * 60L
        private const val ALL_GENRES = "0"
        // Regional Deezer genres missing from its public /genre list; conductor names them in German.
        private val GENRE_FALLBACK = mapOf(457 to "Audiobooks", 459 to "German music")
        private const val SEEDS = "seeds"
        private const val SEED_COUNT = 5
        private const val CHART_SIZE = 20
        private const val PAGE_SIZE = 25
        private const val MATCH_PARALLELISM = 6
        private const val MIX_COUNT = 2
        private const val QUICK_PICKS = 6
        private const val MARK_PLAYED_MS = 30_000L
        private const val POPULAR_SHOWN = 5
        private const val MORE_AFTER = 8
    }
}
