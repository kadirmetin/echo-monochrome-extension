package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.common.helpers.ContinuationCallback.Companion.await
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Apple Music's public "most played" charts, one per country (no key needed). Deezer's own country
 * charts mirror the global one for small markets, so this is the local chart. Songs are matched to Monochrome.
 */
class AppleCharts(private val client: OkHttpClient) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun topSongs(country: String, limit: Int): List<AppleSong> {
        val url = "https://rss.marketingtools.apple.com/api/v2/${country.lowercase()}/music/most-played/$limit/songs.json"
        val body = client.newCall(Request.Builder().url(url).build()).await().use {
            if (!it.isSuccessful) error("No Apple Music chart for $country (${it.code})")
            it.body.string()
        }
        return json.decodeFromString<AppleFeed>(body).feed.results
    }
}

@Serializable
data class AppleFeed(val feed: AppleResults = AppleResults())

@Serializable
data class AppleResults(val results: List<AppleSong> = emptyList())

@Serializable
data class AppleSong(val id: String, val name: String = "", val artistName: String = "")
