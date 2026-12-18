package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.common.helpers.ContinuationCallback.Companion.await
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** Thin client for https://conductor.monochrome.st (spec: https://docs.monochrome.st/openapi.yaml). */
class MonochromeApi(client: OkHttpClient) {

    companion object {
        const val BASE = "https://conductor.monochrome.st"
        const val CHALLENGE_URL = "https://monochrome.st/challenge"

        // Sent by both the challenge WebView and OkHttp, in case a session is tied to the client.
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        private val JSON_TYPE = "application/json".toMediaType()
        private val TEXT_TYPE = "text/plain".toMediaType()
    }

    class SessionRequired : Exception("Monochrome session expired")
    class NotAvailable : Exception("This track isn't available on Monochrome right now")
    class InvalidCredential : Exception("Monochrome rejected the API key or playback check")

    private val client = client.newBuilder()
        .readTimeout(30, TimeUnit.SECONDS) // uncached radio/discover responses can take 10s+
        .addInterceptor { it.proceed(it.request().newBuilder().header("User-Agent", USER_AGENT).build()) }
        .build()

    val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    // ── Catalog & discover (no session needed) ───────────────────────────────

    suspend fun search(query: String, limit: Int = 20): MSearch =
        get(url("catalog/search") { addQueryParameter("q", query).addQueryParameter("limit", "$limit") })

    /** Tracks only; same shape as [search]. */
    suspend fun searchTracks(query: String, limit: Int = 5): List<MTrack> =
        get<MSearch>(url("catalog/search/tracks") { addQueryParameter("q", query).addQueryParameter("limit", "$limit") }).tracks

    suspend fun release(id: String): MRelease = get(url("catalog/releases", id))
    suspend fun artist(id: String): MArtist = get(url("catalog/artists", id))

    suspend fun genres(): List<MGenre> = get<MGenres>(url("v2/discover/genres")).genres

    suspend fun explore(genre: String?): MExplore =
        get(url("v2/discover/explore") { genre?.let { addQueryParameter("genre", it) } })

    suspend fun radio(seedIds: List<String>, limit: Int = 30): List<MTrack> =
        get<MTracks>(url("v2/discover/radio") {
            addQueryParameter("ids", seedIds.joinToString(",")).addQueryParameter("limit", "$limit")
        }).tracks

    suspend fun relatedAlbums(seedIds: List<String>, limit: Int = 12): List<MRelease> =
        get<MReleases>(url("v2/discover/albums") {
            addQueryParameter("ids", seedIds.joinToString(",")).addQueryParameter("limit", "$limit")
        }).albums

    suspend fun similarArtists(id: String, name: String?): List<MArtistRef> =
        get<MArtists>(url("v2/discover/artist", id, "similar") { name?.let { addQueryParameter("name", it) } }).artists

    // ── Session & playback ────────────────────────────────────────────────────

    /** Exchanges either `{"key": …}` (API key) or `{"token": …}` (Turnstile) for a session. */
    suspend fun createSession(field: String, value: String): MSession {
        val body = buildJsonObject { put(field, value) }.toString().toRequestBody(JSON_TYPE)
        val response = client.newCall(Request.Builder().url(url("session")).post(body).build()).await()
        response.use {
            if (it.code == 403) throw InvalidCredential()
            if (!it.isSuccessful) error("Monochrome session request failed: ${it.code}")
            return json.decodeFromString(it.body.string())
        }
    }

    suspend fun play(id: String, quality: String, session: String, failedRid: String?): MPlay =
        get(url("v2/play", id) {
            addQueryParameter("q", quality)
            failedRid?.let { addQueryParameter("failed", it) }
            addQueryParameter("s", session)
        })

    /** Fetches the first byte of a playback link: true if it serves audio. Returns (ok, ms). */
    suspend fun probe(url: String): Pair<Boolean, Long> {
        val start = System.currentTimeMillis()
        val ok = runCatching {
            client.newCall(Request.Builder().url(url).header("Range", "bytes=0-0").build()).await()
                .use { it.isSuccessful }
        }.getOrDefault(false)
        return ok to System.currentTimeMillis() - start
    }

    /** Playback outcome report the API asks for; failures are ignored. */
    suspend fun report(rid: String, ok: Boolean, ms: Long, lossless: Boolean) {
        val body = buildJsonObject { put("ok", ok); put("ms", ms); put("lossless", lossless) }
            .toString().toRequestBody(TEXT_TYPE)
        runCatching {
            client.newCall(Request.Builder().url(url("v2/report", rid)).post(body).build()).await().close()
        }
    }

    fun resolve(link: String): String = BASE.toHttpUrl().resolve(link)?.toString() ?: link

    // ── Plumbing ──────────────────────────────────────────────────────────────

    private fun url(path: String, vararg ids: String, query: HttpUrl.Builder.() -> Unit = {}): HttpUrl =
        BASE.toHttpUrl().newBuilder().addPathSegments(path)
            .apply { ids.forEach { addPathSegment(it) } } // IDs like "x:…" are opaque: encode, never parse
            .apply(query).build()

    private suspend inline fun <reified T> get(url: HttpUrl): T {
        var attempt = 0
        while (true) {
            val response = client.newCall(Request.Builder().url(url).build()).await()
            response.use {
                when {
                    it.isSuccessful -> return json.decodeFromString(it.body.string())
                    it.code == 401 -> throw SessionRequired()
                    it.code == 404 -> throw NotAvailable()
                    // 429 asks us to wait Retry-After; 502/503 are temporary.
                    (it.code == 429 || it.code in 502..503) && attempt < 3 -> {
                        val wait = it.header("Retry-After")?.toLongOrNull()?.coerceIn(1, 30) ?: (attempt + 1L)
                        attempt++
                        delay(wait * 1000)
                    }
                    else -> error("Monochrome request failed: ${it.code}")
                }
            }
        }
    }
}
