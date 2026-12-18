package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.common.models.Album
import dev.brahmkshatriya.echo.common.models.Artist
import dev.brahmkshatriya.echo.common.models.EchoMediaItem
import dev.brahmkshatriya.echo.common.models.ImageHolder
import dev.brahmkshatriya.echo.common.models.Playlist
import dev.brahmkshatriya.echo.common.models.Track
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

internal fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
private fun JsonObject.num(key: String) = (this[key] as? JsonPrimitive)?.doubleOrNull
private fun JsonObject.obj(key: String) = this[key] as? JsonObject

/**
 * Converts the records monochrome.st keeps in an account (/api/sync) to Echo items and back.
 * Shapes follow the site: library = {tracks, albums, artists, playlists, mixes} maps by ID, each record
 * with addedAt (ms); history = newest-first tracks with timestamp; durations in seconds.
 */
object SyncMapper {
    private val UUID = Regex("""^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$""", RegexOption.IGNORE_CASE)
    private const val HISTORY_LIMIT = 100 // the site's own cap

    /** Records saved before Monochrome moved to its own catalog use TIDAL's numeric IDs. */
    fun isLegacy(id: String) = id.isNotEmpty() && id.all(Char::isDigit)

    /** Covers are URLs, or TIDAL image UUIDs on older records. */
    private fun coverUrl(cover: String?): String? = when {
        cover == null -> null
        cover.startsWith("http") -> cover
        UUID.matches(cover) -> "https://resources.tidal.com/images/${cover.replace('-', '/')}/640x640.jpg"
        else -> null
    }

    // Some fields may come back as JSON strings.
    private fun parsed(element: JsonElement?): JsonElement? =
        if (element is JsonPrimitive && element.isString) runCatching { Json.parseToJsonElement(element.content) }.getOrNull()
        else element

    private fun library(sync: JsonObject) = parsed(sync["library"]) as? JsonObject ?: JsonObject(emptyMap())

    /** Records of one library type ("tracks", "albums", "artists"), newest first. */
    private fun records(sync: JsonObject, type: String): List<JsonObject> =
        (library(sync)[type] as? JsonObject)?.values?.filterIsInstance<JsonObject>()
            ?.sortedByDescending { it.num("addedAt") ?: 0.0 }.orEmpty()

    private fun artistRefs(o: JsonObject): List<MArtistRef> =
        ((o["artists"] as? JsonArray)?.filterIsInstance<JsonObject>()?.takeIf { it.isNotEmpty() } ?: listOfNotNull(o.obj("artist")))
            .map { MArtistRef(artistId = it.str("id"), name = it.str("name")) }

    fun track(o: JsonObject): Track? {
        val id = o.str("id") ?: return null
        val album = o.obj("album")
        return Mapper.track(
            MTrack(
                id = id,
                title = o.str("title") ?: "",
                artists = artistRefs(o),
                releaseId = album?.str("id"),
                albumTitle = album?.str("title"),
                artwork = coverUrl(album?.str("cover") ?: o.str("cover")),
                duration = o.num("duration")?.let { (it * 1000).toLong() },
                explicit = (o["explicit"] as? JsonPrimitive)?.contentOrNull == "true",
                isrc = o.str("isrc"),
                trackNumber = o.num("trackNumber")?.toLong(),
                discNumber = o.num("discNumber")?.toLong(),
            )
        )
    }

    private fun album(o: JsonObject): Album? = o.str("id")?.let { id ->
        Mapper.album(
            MRelease(
                id = id, title = o.str("title") ?: "", artists = artistRefs(o), releaseType = o.str("type"),
                releaseDate = o.str("releaseDate"), artwork = coverUrl(o.str("cover")),
                trackCount = o.num("numberOfTracks")?.toLong(),
            )
        )
    }

    private fun artist(o: JsonObject): Artist? =
        Mapper.artist(MArtistRef(artistId = o.str("id"), name = o.str("name"), avatar = coverUrl(o.str("picture"))))

    fun likedTracks(sync: JsonObject) = records(sync, "tracks").mapNotNull(::track)

    /** Saved albums and artists, newest first. */
    fun savedItems(sync: JsonObject): List<EchoMediaItem> =
        (records(sync, "albums").map { it to album(it) } + records(sync, "artists").map { it to artist(it) })
            .sortedByDescending { it.first.num("addedAt") ?: 0.0 }.mapNotNull { it.second }

    fun history(sync: JsonObject): List<Track> =
        (parsed(sync["history"]) as? JsonArray)?.filterIsInstance<JsonObject>()?.mapNotNull(::track)?.distinctBy { it.id }.orEmpty()

    /** Playlists the user made on monochrome.st, as `mono:<id>`. */
    fun userPlaylists(sync: JsonObject): List<Pair<Playlist, List<Track>>> =
        (parsed(sync["userPlaylists"]) as? JsonObject)?.values?.filterIsInstance<JsonObject>()
            ?.sortedByDescending { it.num("updatedAt") ?: 0.0 }
            ?.mapNotNull { o ->
                val id = o.str("id") ?: return@mapNotNull null
                val tracks = (o["tracks"] as? JsonArray)?.filterIsInstance<JsonObject>()?.mapNotNull(::track).orEmpty()
                Playlist(
                    id = PLAYLIST_PREFIX + id,
                    title = o.str("name") ?: "Untitled playlist",
                    isEditable = false,
                    isPrivate = (o["isPublic"] as? JsonPrimitive)?.contentOrNull != "true",
                    cover = coverUrl(o.str("cover"))?.let { Mapper.image(it) } ?: tracks.firstOrNull()?.cover,
                    trackCount = tracks.size.toLong(),
                    duration = tracks.sumOf { it.duration ?: 0 },
                    description = o.str("description"),
                    subtitle = "Your playlist",
                ) to tracks
            }.orEmpty()

    const val PLAYLIST_PREFIX = "mono:"

    private fun ImageHolder?.url() = (this as? ImageHolder.NetworkRequestImageHolder)?.request?.url

    private fun kotlinx.serialization.json.JsonObjectBuilder.putArtists(artists: List<Artist>) {
        artists.firstOrNull()?.let { a -> putJsonObject("artist") { put("id", a.id); put("name", a.name) } }
        putJsonArray("artists") { artists.forEach { a -> addJsonObject { put("id", a.id); put("name", a.name) } } }
    }

    /** A record in the site's format. Returns null for items the site can't store. */
    private fun record(item: EchoMediaItem, now: Long): JsonObject? = when (item) {
        is Track -> buildJsonObject {
            put("id", item.id)
            put("title", item.title)
            item.duration?.let { put("duration", it / 1000) }
            put("explicit", item.isExplicit)
            putArtists(item.artists)
            item.album?.let { album ->
                putJsonObject("album") {
                    put("id", album.id); put("title", album.title); put("cover", (album.cover ?: item.cover).url())
                }
            }
            item.isrc?.let { put("isrc", it) }
            item.albumOrderNumber?.let { put("trackNumber", it) }
            item.albumDiscNumber?.let { put("discNumber", it) }
            put("addedAt", now)
        }
        is Album -> buildJsonObject {
            put("id", item.id)
            put("title", item.title)
            put("cover", item.cover.url())
            putArtists(item.artists)
            put("explicit", item.isExplicit)
            item.trackCount?.let { put("numberOfTracks", it) }
            put("type", item.type?.let { if (it == Album.Type.LP) "ALBUM" else it.name.uppercase() } ?: "ALBUM")
            put("addedAt", now)
        }
        is Artist -> buildJsonObject {
            put("id", item.id); put("name", item.name); put("picture", item.cover.url()); put("addedAt", now)
        }
        else -> null
    }

    /** The library with [item] added or removed; null if the site has no place for it. */
    fun libraryWith(sync: JsonObject, item: EchoMediaItem, add: Boolean, now: Long): JsonObject? {
        val type = when (item) {
            is Track -> "tracks"
            is Album -> "albums"
            is Artist -> "artists"
            else -> return null
        }
        val record = record(item, now) ?: return null
        val library = library(sync)
        val items = (library[type] as? JsonObject).orEmpty() - item.id
        return JsonObject(library + (type to JsonObject(if (add) items + (item.id to record) else items)))
    }

    /** History with [track] played now, newest first. */
    fun historyWith(sync: JsonObject, track: Track, now: Long): JsonArray {
        val old = (parsed(sync["history"]) as? JsonArray).orEmpty()
        val entry = JsonObject(record(track, now)!! - "addedAt" + ("timestamp" to JsonPrimitive(now)))
        return buildJsonArray { add(entry); old.take(HISTORY_LIMIT - 1).forEach { add(it) } }
    }
}
