package ai.nexmail.push

import android.app.Activity
import android.os.Bundle

/** Where a tap on a push lands: notes it and brings the app to the front. */
public class OpenActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            NexmailNotification.parse(intent.getStringExtra(NexmailNotification.KEY))?.let(Nexmail::tapped)
        }
        // Without its package it is the same intent the home screen uses, so an
        // app that is already open is brought back as it was, not started again.
        packageManager.getLaunchIntentForPackage(packageName)?.let { startActivity(it.setPackage(null)) }
        finish()
    }
}
