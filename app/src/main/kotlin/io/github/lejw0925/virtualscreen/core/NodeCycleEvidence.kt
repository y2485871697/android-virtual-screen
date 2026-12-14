package io.github.lejw0925.virtualscreen.core

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/** Per snapshot. Records only local ordinals, structural counts and equality flags. No raw IDs,
 * labels, coordinates, hashes, window titles or node references survive the comparison. */
internal class NodeCycleEvidence {
    private val samples = mutableListOf<String>()
    private var hits = 0

    fun record(path: LinkedHashSet<AccessibilityNodeInfo>, ordinal: IntArray,
               child: AccessibilityNodeInfo, slot: Int) {
        hits++
        if (hits > MAX_SAMPLES) return
        // A diagnostic getter failing must not turn a safe truncation into an observation failure.
        val sample = try {
            val depth = path.size + 1
            val index = path.indexOfFirst { child == it }
            if (index < 0) "depth=$depth unresolved=true" else {
                val ancestor = path.elementAt(index)
                val parent = path.last()
                val distance = path.size - index
                val relation = when (distance) { 1 -> "self"; 2 -> "parent"; else -> "ancestor" }
                val a = Rect().also { ancestor.getBoundsInScreen(it) }
                val b = Rect().also { child.getBoundsInScreen(it) }
                buildString {
                    append("depth=$depth parent=${ordinal[depth - 2]} slot=$slot target=${ordinal[index]}")
                    append(" target_depth=${index + 1} back=$distance edge=$relation")
                    append(" ref=${child === ancestor} uid=${compare(ancestor.uniqueId, child.uniqueId)}")
                    append(" win=${if (ancestor.windowId < 0 || child.windowId < 0) "na" else if (ancestor.windowId == child.windowId) "same" else "diff"}")
                    append(" class=${compare(ancestor.className, child.className)} res=${compare(ancestor.viewIdResourceName, child.viewIdResourceName)}")
                    append(" rect=${a == b} children=${ancestor.childCount}/${child.childCount}")
                    append(" visible=${ancestor.isVisibleToUser}/${child.isVisibleToUser}")
                    append(" scroll=${ancestor.isScrollable}/${parent.isScrollable}/${child.isScrollable}")
                }
            }
        } catch (_: Exception) { "depth=${path.size + 1} unavailable=true" }
        samples += sample
    }

    fun summary(collected: Int, elapsedMs: Long): String? {
        if (hits == 0) return null
        return "hits=$hits sampled=${samples.size} collected=$collected elapsed_ms=$elapsedMs " +
            samples.joinToString(" | ")
    }

    private fun compare(a: CharSequence?, b: CharSequence?): String = when {
        a.isNullOrEmpty() && b.isNullOrEmpty() -> "na"
        a.isNullOrEmpty() || b.isNullOrEmpty() -> "partial"
        a.toString() == b.toString() -> "same"
        else -> "diff"
    }

    private companion object { const val MAX_SAMPLES = 4 }
}
