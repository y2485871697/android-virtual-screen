package io.github.lejw0925.virtualscreen.ui

internal fun immersiveViewer(display: Boolean, pip: Boolean, approval: Boolean, inactive: Boolean) =
    display && !pip && !approval && !inactive

/** Only a new validated surface or first compatibility frame starts the input epoch. */
internal class ViewerInputGate {
    private var since: Long? = null
    fun block() { since = null }
    fun update(ready: Boolean, now: Long) {
        if (!ready) block() else if (since == null) since = now
    }
    fun accepts(down: Long) = since?.let { down >= it } ?: false
}

/** Describe existing rejection conditions; never authorize a touch from diagnostics. */
internal fun viewerInactiveStage(disposed: Boolean, started: Boolean, bound: Boolean): String? = when {
    disposed -> "inactive_disposed"
    !started && !bound -> "inactive_unbound"
    !bound -> "inactive_missing_session"
    !started -> "inactive_not_started"
    else -> null
}

/** Fixed stages only, never record coordinates, identifiers, text or MotionEvents. */
internal object ViewerTouchLog {
    private val last = mutableMapOf<String, Long>()
    @Synchronized fun note(stage: String) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - (last[stage] ?: -1500L) < 1500L) return
        last[stage] = now
        android.util.Log.i("DaiyuViewerTouch", stage)
    }
}
