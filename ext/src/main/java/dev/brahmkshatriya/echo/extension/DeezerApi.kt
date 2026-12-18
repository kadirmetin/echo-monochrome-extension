package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.common.helpers.ContinuationCallback.Companion.await
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Deezer's public API (no key), for what conductor lacks: localized genre names and pictures, and
 * editorial/country playlists. Conductor's genre IDs are Deezer's. Tracks are matched to Monochrome's catalog.
 */
class DeezerApi(private val client: OkHttpClient) {

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    /** Genres with names in [language] (Deezer localizes by Accept-Language). */
    suspend fun genres(language: String): List<DzGenre> =
        get<DzList<DzGenre>>("genre", language).data

    /** Editorial playlists for a genre; 0 is all genres. */
    suspend fun chartPlaylists(genreId: String): List<DzPlaylist> =
        get<DzList<DzPlaylist>>("chart/$genreId/playlists?limit=20").data

    suspend fun searchPlaylists(query: String, limit: Int = 12): List<DzPlaylist> =
        get<DzList<DzPlaylist>>("search/playlist?q=${java.net.URLEncoder.encode(query, "UTF-8")}&limit=$limit").data

    /** The caller's country (ISO code) by IP. */
    suspend fun country(): String? = get<DzInfos>("infos").countryIso

    suspend fun playlist(id: String): DzPlaylist = get("playlist/$id")

    suspend fun playlistTracks(id: String, index: Int, limit: Int): DzList<DzTrack> =
        get("playlist/$id/tracks?index=$index&limit=$limit")

    private suspend inline fun <reified T> get(path: String, language: String? = null): T {
        val request = Request.Builder().url("$BASE/$path")
            .apply { language?.let { header("Accept-Language", it) } }.build()
        val body = client.newCall(request).await().use {
            if (!it.isSuccessful) error("Deezer request failed: ${it.code}")
            it.body.string()
        }
        // Deezer answers errors (quota, missing items) with 200 and {"error": …}.
        if (body.startsWith("{\"error\"")) error("Deezer request failed: $body")
        return json.decodeFromString(body)
    }

    companion object {
        private const val BASE = "https://api.deezer.com"
    }
}

@Serializable
data class DzList<T>(val data: List<T> = emptyList(), val total: Int? = null, val next: String? = null)

@Serializable
data class DzGenre(val id: Int, val name: String, @SerialName("picture_medium") val picture: String? = null)

@Serializable
data class DzArtist(val name: String = "")

@Serializable
data class DzTrack(
    val id: Long,
    val title: String = "",
    @SerialName("title_short") val titleShort: String? = null,
    val isrc: String? = null,
    val artist: DzArtist = DzArtist(),
)

@Serializable
data class DzPlaylist(
    val id: Long,
    val title: String = "",
    val description: String? = null,
    @SerialName("picture_xl") val picture: String? = null,
    @SerialName("nb_tracks") val trackCount: Long? = null,
    val duration: Long? = null,
)

@Serializable
data class DzInfos(@SerialName("country_iso") val countryIso: String? = null)
