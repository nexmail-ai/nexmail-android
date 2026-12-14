package ai.nexmail.push

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import java.util.Locale
import java.util.TimeZone

/** Between Android and the engine: the push token, the permission and the app's comings and goings. */
internal class AppBridge(
    private val application: Application,
    private val report: (NexmailError) -> Unit,
) : Application.ActivityLifecycleCallbacks {
    private val main = Handler(Looper.getMainLooper())
    private var visible = 0

    @Volatile
    private var firebase: FirebaseConfig? = null

    val engine = Engine(
        store = FileStateStore(stateFile(application)),
        transport = HttpTransport,
        scheduler = Threads(),
        onFirebase = { config ->
            firebase = config
            fetchToken(config)
        },
        report = report,
    )

    fun watch() {
        Notifications.createChannel(application)
        application.registerActivityLifecycleCallbacks(this)
    }

    /** Tells the engine what this phone is like now. It sends only a change. */
    fun refresh() = engine.describe(
        Registration(
            permission = Permission.state(application),
            appVersion = application.packageManager.getPackageInfo(application.packageName, 0).versionName,
            osVersion = Build.VERSION.RELEASE,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
            locale = Locale.getDefault().toLanguageTag(),
            timezone = TimeZone.getDefault().id,
        ),
    )

    fun removeShown() = Notifications.removeAll(application)

    /**
     * Firebase is started here, beside any the app has of its own, so the app
     * needs no google-services.json and no Gradle plugin.
     */
    private fun fetchToken(config: FirebaseConfig, attempt: Int = 1) {
        val name = "nexmail-${config.applicationId}"
        try {
            val app = FirebaseApp.getApps(application).find { it.name == name }
                ?: FirebaseApp.initializeApp(
                    application,
                    FirebaseOptions.Builder()
                        .setProjectId(config.projectId)
                        .setApplicationId(config.applicationId)
                        .setApiKey(config.apiKey)
                        .setGcmSenderId(config.senderId)
                        .build(),
                    name,
                )
            // Registration IDs replace tokens one day; until then this is the
            // call every FCM app makes.
            @Suppress("DEPRECATION")
            app.get(FirebaseMessaging::class.java).token.addOnCompleteListener { task ->
                if (task.isSuccessful) engine.setToken(task.result) else noToken(config, attempt)
            }
        } catch (_: RuntimeException) {
            // For example another SDK started the same name with other options.
            noToken(config, attempt)
        }
    }

    private fun noToken(config: FirebaseConfig, attempt: Int) {
        if (attempt < TOKEN_ATTEMPTS) {
            main.postDelayed({ fetchToken(config, attempt + 1) }, attempt * TOKEN_RETRY_MS)
        } else {
            report(NexmailError.NoPushToken)
        }
    }

    override fun onActivityStarted(activity: Activity) {
        if (visible++ > 0) return
        if (Notifications.anyShown(application)) engine.badgeCleared()
        engine.resume()
        refresh()
        // Google replaces a token now and then, and tells only the default app.
        firebase?.let { fetchToken(it) }
    }

    override fun onActivityStopped(activity: Activity) {
        visible = maxOf(0, visible - 1)
        if (visible == 0) engine.flush()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    private companion object {
        const val TOKEN_ATTEMPTS = 4
        const val TOKEN_RETRY_MS = 10_000L
    }
}
