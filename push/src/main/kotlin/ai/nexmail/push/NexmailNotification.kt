package ai.nexmail.push

import org.json.JSONException
import org.json.JSONObject

/** A push sent through nexmail. */
public class NexmailNotification internal constructor(
    /** Null for a push sent without one, such as a test. */
    public val messageId: String?,
    /** Where a tap should go, exactly as it was sent. */
    public val url: String?,
    /** The `data` it was sent with. */
    public val data: JSONObject,
) {
    internal companion object {
        /** The key nexmail's fields are under, as one string of JSON. */
        const val KEY: String = "nexmail"

        /** Null when the push did not come from nexmail. */
        fun parse(envelope: String?): NexmailNotification? {
            val json = try {
                JSONObject(envelope ?: return null)
            } catch (_: JSONException) {
                return null
            }
            return NexmailNotification(
                messageId = json.text("messageId"),
                url = json.text("url"),
                data = json.optJSONObject("data") ?: JSONObject(),
            )
        }
    }
}
