package io.github.lejw0925.virtualscreen.core

import kotlinx.coroutines.CancellationException

/** Synchronous on the service main thread. Never suspend while changing the service cache.
 * A disabled or unavailable cache cannot provide an enabled/disabled pair. */
internal object ColdCycleCheck {
    fun run(enabled: () -> Boolean, setEnabled: (Boolean) -> Boolean,
            onRestoreFailure: () -> Unit, read: () -> String): String {
        var restore = "unchanged"
        val result = try {
            if (!enabled()) return "cold=cache_off restore=unchanged"
            try {
                if (!setEnabled(false) || enabled()) "cold=disable_failed" else read()
            } finally {
                // Even a failing setter can have partially changed the remote connection.
                val restored = try { setEnabled(true) && enabled() } catch (_: Exception) { false }
                restore = if (restored) "ok" else "failed"
                if (!restored) onRestoreFailure()
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            "cold=unavailable"
        }
        return "$result restore=$restore"
    }
}
