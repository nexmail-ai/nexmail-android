package ai.nexmail.push

/** Never given a token, a user ID, a signature or a push's content. */
internal object Log {
    fun error(message: String) {
        android.util.Log.e("NexmailPush", message)
    }
}
