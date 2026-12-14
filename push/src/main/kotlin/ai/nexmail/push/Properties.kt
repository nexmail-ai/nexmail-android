package ai.nexmail.push

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** The app's properties as the JSON they are kept and sent as. */
internal object Properties {
    private const val LARGEST = 8 * 1024

    /** Null when JSON cannot hold them or they are too large. */
    fun json(properties: Map<String, Any?>): String? = try {
        plain(properties).toString().takeIf { it.toByteArray().size <= LARGEST }
    } catch (_: IllegalArgumentException) {
        null
    }

    // java.time needs Android 8.
    fun iso(time: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }
        .format(Date(time))

    private fun plain(value: Any?): Any = when (value) {
        null, JSONObject.NULL -> JSONObject.NULL
        is String, is Boolean, is Int, is Long, is Short, is Byte -> value
        is Number -> value.toDouble().also { require(it.isFinite()) }
        is Date -> iso(value.time)
        is Map<*, *> -> JSONObject().apply {
            value.forEach { (key, item) ->
                require(key is String)
                put(key, plain(item))
            }
        }
        is Iterable<*> -> JSONArray().apply { value.forEach { put(plain(it)) } }
        is Array<*> -> plain(value.asList())
        else -> throw IllegalArgumentException()
    }
}
