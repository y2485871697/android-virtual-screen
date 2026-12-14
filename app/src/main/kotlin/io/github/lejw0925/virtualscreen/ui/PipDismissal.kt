package io.github.lejw0925.virtualscreen.ui

import android.app.PendingIntent
import android.app.RemoteAction
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import io.github.lejw0925.virtualscreen.R
import io.github.lejw0925.virtualscreen.RuntimeNotification
import io.github.lejw0925.virtualscreen.VirtualScreenForegroundService

/** System close button. A previous window's action must never target a replacement display. */
internal fun closePipAction(context: Context, session: String): RemoteAction {
    val title = context.getString(R.string.notification_close_display)
    val intent = Intent(context, VirtualScreenForegroundService::class.java)
        .setAction(VirtualScreenForegroundService.ACTION_CLOSE_DISPLAY)
        .setData(Uri.Builder().scheme("virtualscreen").authority("pip-close").appendPath(session).build())
        .putExtra(RuntimeNotification.EXTRA_SESSION, session)
    val close = PendingIntent.getService(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    return RemoteAction(Icon.createWithResource(context, R.drawable.ic_notification_close), title, title, close)
}

/** Drag-to-dismiss may stop the pinned task and unpin it in either order, without finishing it.
 * Expansion instead resumes the viewer. Neither a stop by itself nor leaving PiP alone is a close. */
internal class PipDismissal {
    private var session: String? = null
    private var stopped = false
    private var unpinned = false
    fun entered(id: String?) { session = id; stopped = false; unpinned = false }
    fun reset() = entered(null)
    fun exited(): String? { unpinned = true; return consume() }
    fun stopped(stillPinned: Boolean): String? {
        stopped = true
        if (!stillPinned) unpinned = true
        return consume()
    }
    fun finished(): String? = session.also { reset() }
    private fun consume() = if (stopped && unpinned) finished() else null
}
