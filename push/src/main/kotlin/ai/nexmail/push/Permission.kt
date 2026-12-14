package ai.nexmail.push

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationManagerCompat
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue

internal object Permission {
    fun state(context: Context): String = when {
        allowed(context) -> "granted"
        Build.VERSION.SDK_INT >= 33 && !asked(context).exists() && !granted(context) -> "not_determined"
        else -> "denied"
    }

    fun allowed(context: Context): Boolean =
        NotificationManagerCompat.from(context).areNotificationsEnabled() && !Notifications.channelOff(context)

    fun granted(context: Context): Boolean = Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Android does not say whether its question was ever shown. */
    private fun asked(context: Context) = File(context.noBackupFilesDir, "nexmail-push/asked")

    fun noteAsked(context: Context) {
        try {
            asked(context).apply { parentFile?.mkdirs() }.createNewFile()
        } catch (_: IOException) {
            Log.error("Could not save the push state")
        }
    }
}

/** Shows nothing of its own: it is there because only an activity gets Android's answer. */
public class PermissionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT < 33 || Permission.granted(this)) return done()
        // Made again while the question is up: the first one still gets the answer.
        if (savedInstanceState == null) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        // Empty: interrupted, so the question can be asked again.
        if (results.isNotEmpty()) Permission.noteAsked(this)
        done()
    }

    private fun done() {
        val allowed = Permission.allowed(this)
        while (true) (callbacks.poll() ?: break)(allowed)
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    internal companion object {
        private val callbacks = ConcurrentLinkedQueue<(Boolean) -> Unit>()

        fun ask(context: Context, onResult: (Boolean) -> Unit) {
            if (Permission.granted(context)) return onResult(Permission.allowed(context))
            callbacks += onResult
            val intent = Intent(context, PermissionActivity::class.java)
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }
}
