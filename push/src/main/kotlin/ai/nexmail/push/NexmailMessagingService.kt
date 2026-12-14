package ai.nexmail.push

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/** Gets the pushes that come while the app is in front. */
public class NexmailMessagingService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        Nexmail.handleMessage(this, message)
    }
}
