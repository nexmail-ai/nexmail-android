package ai.nexmail.push

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

internal sealed class Answer {
    data class Ok(val data: JSONObject = JSONObject()) : Answer()

    /** No connection, a busy server, or one that is down. */
    data class Later(val afterSeconds: Long? = null) : Answer()

    /** Asking again gives the same answer. */
    data class Refused(val code: String) : Answer()
}

internal fun interface Transport {
    /** A null body is a GET. Blocks. */
    fun send(path: String, appKey: String, body: JSONObject?): Answer
}

internal object HttpTransport : Transport {
    private const val BASE = "https://api.nexmail.ai/api/v1/push/sdk/"
    private const val TIMEOUT_MS = 15_000
    private const val LARGEST_ANSWER = 64 * 1024

    override fun send(path: String, appKey: String, body: JSONObject?): Answer = try {
        val connection = URL(BASE + path).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            // The API never redirects, and the app key should go nowhere else.
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("X-Nexmail-App-Key", appKey)
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val status = connection.responseCode
            val stream = if (status < 400) connection.inputStream else connection.errorStream
            answer(status, connection.getHeaderField("Retry-After"), stream?.use(::read).orEmpty())
        } finally {
            connection.disconnect()
        }
    } catch (_: IOException) {
        Answer.Later()
    }

    private fun read(stream: InputStream): String {
        val bytes = ByteArray(LARGEST_ANSWER)
        var size = 0
        while (size < bytes.size) {
            val n = stream.read(bytes, size, bytes.size - size)
            if (n < 0) break
            size += n
        }
        return String(bytes, 0, size)
    }

    fun answer(status: Int, retryAfter: String?, body: String): Answer {
        val json = try {
            JSONObject(body)
        } catch (_: JSONException) {
            null
        }
        // Without our shape it is someone else's answer, such as a hotel Wi-Fi
        // sign-in page.
        return when {
            status == 408 || status == 429 || status >= 500 -> Answer.Later(retryAfter?.trim()?.toLongOrNull())
            status in 200..299 -> json?.optJSONObject("data")?.let(Answer::Ok) ?: Answer.Later()
            else -> json?.optJSONObject("error")?.text("code")?.let(Answer::Refused) ?: Answer.Later()
        }
    }
}
