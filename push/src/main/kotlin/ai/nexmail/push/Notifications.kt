package ai.nexmail.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.google.firebase.messaging.RemoteMessage
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

/**
 * Firebase shows a push itself while the app is in the background. This shows
 * the ones that come while it is in front, the same way.
 */
internal object Notifications {
    /** The server names it in every push (nexmail's FCM payload). */
    const val CHANNEL = "nexmail_default"
    private const val LARGEST_IMAGE = 10 * 1024 * 1024
    private const val IMAGE_TIMEOUT_MS = 5_000
    private val requests = AtomicInteger(SystemClock.uptimeMillis().toInt())

    private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)

    fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val name = context.getString(R.string.nexmail_push_channel_name)
        // High: it shows at the top of the screen as it comes. The person's own
        // choice for the channel is kept.
        manager(context).createNotificationChannel(
            NotificationChannel(CHANNEL, name, NotificationManager.IMPORTANCE_HIGH),
        )
    }

    fun channelOff(context: Context): Boolean = Build.VERSION.SDK_INT >= 26 &&
        manager(context).getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE

    private fun shown(context: Context) = if (Build.VERSION.SDK_INT < 26) {
        emptyList()
    } else {
        manager(context).activeNotifications.filter { it.notification.channelId == CHANNEL }
    }

    fun anyShown(context: Context): Boolean = shown(context).isNotEmpty()

    /** The last person's pushes should not stay on the lock screen. */
    fun removeAll(context: Context) = shown(context).forEach { manager(context).cancel(it.tag, it.id) }

    fun show(context: Context, message: RemoteMessage, envelope: String) {
        val content = message.notification ?: return
        val meta = context.packageManager
            .getApplicationInfo(context.packageName, PackageManager.GET_META_DATA).metaData ?: Bundle.EMPTY
        val icon = meta.getInt("com.google.firebase.messaging.default_notification_icon")
        val color = meta.getInt("com.google.firebase.messaging.default_notification_color")
        val title = content.title ?: context.applicationInfo.loadLabel(context.packageManager)
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(if (icon != 0) icon else context.applicationInfo.icon)
            .setContentTitle(title)
            .setContentText(content.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content.body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(open(context, envelope))
        if (color != 0) builder.setColor(context.getColor(color))
        content.notificationCount?.let(builder::setNumber)
        content.imageUrl?.let(::image)?.let {
            builder.setLargeIcon(it)
            builder.setStyle(
                NotificationCompat.BigPictureStyle().bigPicture(it).bigLargeIcon(null as Bitmap?),
            )
        }
        // The tag replaces an earlier push with the same collapse ID, as Firebase does.
        val tag = content.tag ?: "nexmail:${requests.incrementAndGet()}"
        manager(context).notify(tag, 0, builder.build())
    }

    private fun open(context: Context, envelope: String): PendingIntent = PendingIntent.getActivity(
        context,
        requests.incrementAndGet(),
        Intent(context, OpenActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(NexmailNotification.KEY, envelope),
        PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** Blocks: Firebase calls its service off the main thread. Null shows the push without it. */
    private fun image(uri: Uri): Bitmap? {
        if (!"https".equals(uri.scheme, ignoreCase = true)) return null
        return try {
            val connection = URL(uri.toString()).openConnection() as HttpURLConnection
            connection.connectTimeout = IMAGE_TIMEOUT_MS
            connection.readTimeout = IMAGE_TIMEOUT_MS
            try {
                val bytes = ByteArrayOutputStream()
                connection.inputStream.use { stream ->
                    val part = ByteArray(16 * 1024)
                    while (true) {
                        val n = stream.read(part)
                        if (n < 0) break
                        bytes.write(part, 0, n)
                        if (bytes.size() > LARGEST_IMAGE) return null
                    }
                }
                decode(bytes.toByteArray())
            } finally {
                connection.disconnect()
            }
        } catch (_: IOException) {
            null
        }
    }

    /** A small file can hold a picture too large for memory, so it is read at about screen width. */
    private fun decode(bytes: ByteArray): Bitmap? {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
        var sample = 1
        while (maxOf(size.outWidth, size.outHeight) / sample > 2048) sample *= 2
        return BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample },
        )
    }
}
