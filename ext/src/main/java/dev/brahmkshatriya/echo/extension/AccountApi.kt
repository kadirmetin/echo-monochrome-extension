package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.common.helpers.ContinuationCallback.Companion.await
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Monochrome accounts (better-auth at api.monochrome.st), as used by monochrome.st.
 * A Bearer token reads and writes the account's library, history and playlists through /api/sync.
 */
class AccountApi(client: OkHttpClient) {

    class Expired : Exception("Your Monochrome sign-in expired")
    class Rejected(message: String) : Exception(message)

    private val client = client.newBuilder().addInterceptor {
        it.proceed(it.request().newBuilder().header("User-Agent", MonochromeApi.USER_AGENT).header("Origin", ORIGIN).build())
    }.build()

    private val json = Json { ignoreUnknownKeys = true }

    /** Returns the session token. */
    suspend fun signInWithEmail(email: String, password: String): String {
        val body = buildJsonObject { put("email", email); put("password", password) }.toString().toRequestBody(JSON_TYPE)
        return call(Request.Builder().url("$BASE/api/auth/sign-in/email").post(body).build()) { response, text ->
            if (!response.isSuccessful) throw Rejected(message(text) ?: "Sign-in failed (${response.code})")
            response.header("set-auth-token") ?: json.parseToJsonElement(text).jsonObject["token"]?.jsonPrimitive?.content
            ?: error("Monochrome didn't return a session")
        }
    }

    /** Page that starts Discord sign-in for [handoff]; the token is then picked up by [pollHandoff]. */
    fun handoffUrl(handoff: String) = "$BASE/api/desktop/login?provider=discord&h=$handoff"

    /** The token once the sign-in for [handoff] finished, null while it's pending. */
    suspend fun pollHandoff(handoff: String): String? =
        call(Request.Builder().url("$BASE/api/desktop/poll?h=$handoff").build()) { response, text ->
            if (response.code == 202 || !response.isSuccessful) return@call null
            val data = json.parseToJsonElement(text).jsonObject
            data["error"]?.let { throw Rejected(data["error_description"]?.jsonPrimitive?.content ?: it.jsonPrimitive.content) }
            data["secret"]?.jsonPrimitive?.content
        }

    suspend fun me(token: String): JsonObject = authorized(token, Request.Builder().url("$BASE/api/me"))

    /** The account's library, history, userPlaylists, userFolders and profile. */
    suspend fun sync(token: String): JsonObject = authorized(token, Request.Builder().url("$BASE/api/sync"))

    /** Replaces the given top-level fields (library, history, userPlaylists…). */
    suspend fun updateSync(token: String, fields: JsonObject): JsonObject =
        authorized(token, Request.Builder().url("$BASE/api/sync").patch(fields.toString().toRequestBody(JSON_TYPE)))

    private suspend fun authorized(token: String, request: Request.Builder): JsonObject =
        call(request.header("Authorization", "Bearer $token").build()) { response, text ->
            if (response.code == 401) throw Expired()
            if (!response.isSuccessful) error(message(text) ?: "Monochrome account request failed: ${response.code}")
            json.parseToJsonElement(text.ifBlank { "{}" }).jsonObject
        }

    private suspend fun <T> call(request: Request, block: (Response, String) -> T): T =
        client.newCall(request).await().use { block(it, it.body.string()) }

    private fun message(text: String) = runCatching {
        json.parseToJsonElement(text).jsonObject["message"]?.jsonPrimitive?.content
    }.getOrNull()

    companion object {
        const val BASE = "https://api.monochrome.st"
        private const val ORIGIN = "https://monochrome.st"
        private val JSON_TYPE = "application/json".toMediaType()
    }
}
