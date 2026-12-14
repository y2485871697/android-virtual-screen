package io.github.lejw0925.virtualscreen.core

import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CancellationException

/** One bounded comparison after the real walk. Only slot numbers and traversal ordinals are copied
 * from the active path. The single owned duplicate is never added to the saved action map. */
internal class CyclePathProbe private constructor(
    private val duplicate: AccessibilityNodeInfo,
    private val windowId: Int,
    private val target: Int,
    private val length: Int,
    private val steps: List<Step>,
) : AutoCloseable {
    private class Step(val slot: Int, val expected: Int)

    companion object {
        const val MAX_READS = 8
        const val BUDGET_MS = 80L

        fun capture(path: LinkedHashSet<AccessibilityNodeInfo>, ordinals: IntArray, slots: IntArray,
                    duplicate: AccessibilityNodeInfo, closingSlot: Int, windowId: Int): CyclePathProbe? {
            val first = path.indexOfFirst { duplicate == it }
            if (first < 0) return null
            val length = path.size - first
            val steps = List(minOf(length, MAX_READS)) { offset ->
                val next = first + offset + 1
                if (next == path.size) Step(closingSlot, ordinals[first]) else Step(slots[next], ordinals[next])
            }
            return CyclePathProbe(AccessibilityNodeInfo.obtain(duplicate), windowId, ordinals[first], length, steps)
        }
    }

    // Returned masks have bit 0 for the first child, not the duplicate itself. Equality is not a
    // substitute for matching structure, and geometry is reported separately from both.
    fun compare(expected: (Int) -> AccessibilityNodeInfo?, allowRead: () -> Boolean,
                now: () -> Long = { SystemClock.elapsedRealtime() },
                childAt: (AccessibilityNodeInfo, Int) -> AccessibilityNodeInfo? = { node, slot -> node.getChild(slot, 0) }): String {
        val start = now()
        var reads = 0
        var checked = 0
        var identity = 0
        var shape = 0
        var geometry = 0
        var uidKnown = 0
        var uidSame = 0
        var firstDiff = 0
        var current = duplicate
        fun finish(reason: String) = "probe=$reason anchor=$target len=$length reads=$reads checked=$checked" +
            " id_mask=$identity shape_mask=$shape rect_mask=$geometry uid_known=$uidKnown uid_same=$uidSame" +
            " first_diff=$firstDiff probe_ms=${now() - start}"
        try {
            if (windowId < 0 || duplicate.windowId != windowId) return finish("window_unknown")
            for (step in steps) {
                if (!allowRead() || now() - start >= BUDGET_MS) return finish("budget")
                if (step.slot !in 0 until current.childCount) return finish("slot_missing")
                val reference = expected(step.expected) ?: return finish("missing_reference")
                if (reference.windowId != windowId) return finish("window_changed")
                reads++
                val next = childAt(current, step.slot) ?: return finish("missing_child")
                val previous = current
                current = next
                if (previous !== duplicate && previous !== next) previous.recycle()
                if (!allowRead() || now() - start >= BUDGET_MS) return finish("budget")
                if (next.windowId != windowId) return finish("window_changed")
                val bit = 1 shl checked
                if (next == reference) identity = identity or bit
                if (next.className?.toString() == reference.className?.toString() &&
                    next.viewIdResourceName == reference.viewIdResourceName && next.childCount == reference.childCount &&
                    next.isScrollable == reference.isScrollable && next.isClickable == reference.isClickable &&
                    next.isEditable == reference.isEditable && next.isVisibleToUser == reference.isVisibleToUser)
                    shape = shape or bit
                if (Rect().also { next.getBoundsInScreen(it) } == Rect().also { reference.getBoundsInScreen(it) })
                    geometry = geometry or bit
                val a = next.uniqueId
                val b = reference.uniqueId
                if (!a.isNullOrBlank() && !b.isNullOrBlank()) {
                    uidKnown = uidKnown or bit
                    if (a == b) uidSame = uidSame or bit
                }
                checked++
                if ((identity and shape and bit) == 0 || ((uidKnown xor uidSame) and bit) != 0) {
                    firstDiff = checked
                    return finish("diverged")
                }
            }
            return finish(if (checked == length) "path_repeated" else "prefix_only")
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            return finish("unavailable")
        } finally {
            if (current !== duplicate) runCatching { current.recycle() }
        }
    }

    override fun close() { runCatching { duplicate.recycle() } }
}
