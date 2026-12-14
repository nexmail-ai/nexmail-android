package ai.nexmail.push

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.firebase.messaging.RemoteMessage
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * App push through nexmail.
 *
 * Call [initialize] in your Application's onCreate. Every method can be called
 * from any thread; callbacks run on the main thread.
 */
public object Nexmail {
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var app: AppBridge? = null
    private var engine: Engine? = null

    /** Calls made before [initialize]. */
    private val early = mutableListOf<(Engine) -> Unit>()

    @Volatile
    private var onError: ((NexmailError) -> Unit)? = null

    // Main thread only.
    private var onOpened: ((NexmailNotification) -> Unit)? = null
    private var earlyTap: NexmailNotification? = null

    /** @param appKey The app key from your push settings (nxa_...). It is public. */
    @JvmStatic
    public fun initialize(context: Context, appKey: String) {
        val application = context.applicationContext as Application
        val (bridge, isNew) = synchronized(lock) {
            app?.let { it to false } ?: run {
                val made = AppBridge(application, ::report)
                app = made
                engine = made.engine
                early.forEach { it(made.engine) }
                early.clear()
                made to true
            }
        }
        val started = bridge.engine.start(appKey)
        if (isNew) bridge.watch()
        if (started) bridge.refresh()
    }

    /**
     * Says who uses the app, by your own user ID. Call it after sign-in and at
     * each start while someone is signed in.
     *
     * @param signature Hex HMAC-SHA256 of the user ID, made on your server with
     *   the app's signing secret. Never make it in the app.
     * @param email Their address, if nexmail should know it. The signature must then
     *   be of the user ID, a newline and the email.
     */
    @JvmStatic
    @JvmOverloads
    public fun login(userId: String, signature: String?, email: String? = null): Unit =
        withEngine { it.login(userId, signature, email) }

    /**
     * What you know about whoever uses the app. Properties merge into what is
     * already there, and a null removes one. Call it as often as you like: only a
     * change is sent.
     */
    @JvmStatic
    @JvmOverloads
    public fun identify(
        firstName: String? = null,
        lastName: String? = null,
        properties: Map<String, Any?> = emptyMap(),
    ): Unit = withEngine { it.identify(firstName, lastName, properties) }

    /**
     * Records something the person did, which can start a flow. It is kept until it
     * has been sent, and what is done before anyone signs in goes to whoever signs
     * in next. Send orders from your server, where they cannot be made up.
     */
    @JvmStatic
    @JvmOverloads
    public fun track(
        name: String,
        properties: Map<String, Any?> = emptyMap(),
        value: Double? = null,
    ): Unit = withEngine { it.track(name, properties, value) }

    /** Call it when they sign out: their pushes stop coming to this phone. */
    @JvmStatic
    public fun logout() {
        withEngine { it.logout() }
        synchronized(lock) { app }?.removeShown()
    }

    /**
     * Asks to show notifications, and says whether they are allowed. Android 13
     * and later shows its question; older versions allow them from the start.
     */
    @JvmStatic
    @JvmOverloads
    public fun requestPermission(context: Context, onResult: (Boolean) -> Unit = {}) {
        PermissionActivity.ask(context) { allowed ->
            synchronized(lock) { app }?.refresh()
            main.post { onResult(allowed) }
        }
    }

    /**
     * Runs when a push is tapped. A tap that started the app waits until this is
     * set. Another app on the phone could fake one, so treat `url` and `data` as
     * you would a link from outside. Null stops it.
     */
    @JvmStatic
    public fun onOpened(handler: ((NexmailNotification) -> Unit)?) {
        main.post {
            onOpened = handler
            if (handler != null) {
                earlyTap?.let(handler)
                earlyTap = null
            }
        }
    }

    /**
     * Runs when something needs fixing: a wrong app key, a bad signature, missing
     * Firebase files. Being offline is not reported.
     */
    @JvmStatic
    public fun onError(handler: ((NexmailError) -> Unit)?) {
        onError = handler
    }

    /**
     * Only for an app with its own FirebaseMessagingService: call it from
     * onMessageReceived. False when the push is not ours.
     */
    @JvmStatic
    public fun handleMessage(context: Context, message: RemoteMessage): Boolean {
        val envelope = message.data[NexmailNotification.KEY]
        if (NexmailNotification.parse(envelope) == null) return false
        Notifications.show(context.applicationContext, message, envelope!!)
        return true
    }

    internal fun tapped(notification: NexmailNotification) {
        notification.messageId?.let { id -> withEngine { it.opened(id) } }
        withEngine { it.badgeCleared() }
        main.post { onOpened?.invoke(notification) ?: run { earlyTap = notification } }
    }

    private fun report(error: NexmailError) {
        Log.error(error.toString())
        main.post { onError?.invoke(error) }
    }

    private fun withEngine(run: (Engine) -> Unit) = synchronized(lock) {
        engine?.let(run) ?: run { early += run }
    }
}

internal class Threads : Scheduler {
    private val state = Executors.newSingleThreadScheduledExecutor { Thread(it, "nexmail-push") }
    private val network = Executors.newSingleThreadExecutor { Thread(it, "nexmail-push-network") }

    override fun state(run: () -> Unit) = state.execute(run)

    override fun network(run: () -> Unit) = network.execute(run)

    override fun later(delayMs: Long, run: () -> Unit) {
        state.schedule(run, delayMs, TimeUnit.MILLISECONDS)
    }
}

internal fun stateFile(context: Context): File = File(context.noBackupFilesDir, "nexmail-push/state.json")
