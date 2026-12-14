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
    private val rootEdge: Boolean,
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
            return CyclePathProbe(AccessibilityNodeInfo.obtain(duplicate), windowId, first == 0, ordinals[first], length, steps)
        }
    }

    // Returned masks have bit 0 for the first child, not the duplicate itself. Equality is not a
    // substitute for matching structure, and geometry is reported separately from both.
    fun compare(expected: (Int) -> AccessibilityNodeInfo?, allowRead: () -> Boolean,
                now: () -> Long = { SystemClock.elapsedRealtime() },
                childAt: (AccessibilityNodeInfo, Int) -> AccessibilityNodeInfo? = { node, slot -> node.getChild(slot, 0) }): String {
        return walk(duplicate, expected, allowRead, now, childAt)
    }

    private fun sameShape(next: AccessibilityNodeInfo, reference: AccessibilityNodeInfo) =
        next.className?.toString() == reference.className?.toString() &&
            next.viewIdResourceName == reference.viewIdResourceName && next.childCount == reference.childCount &&
            next.isScrollable == reference.isScrollable && next.isClickable == reference.isClickable &&
            next.isEditable == reference.isEditable && next.isVisibleToUser == reference.isVisibleToUser

    // The old probe starts from the *duplicate*. This control replays the original walk
    // from a newly acquired window root. Only root-directed, fully bounded paths qualify.
    fun cold(expected: (Int) -> AccessibilityNodeInfo?, allowRead: () -> Boolean,
             enabled: () -> Boolean, setEnabled: (Boolean) -> Boolean, onRestoreFailure: () -> Unit,
             rootAt: (Int) -> AccessibilityNodeInfo?, now: () -> Long = { SystemClock.elapsedRealtime() },
             childAt: (AccessibilityNodeInfo, Int) -> AccessibilityNodeInfo? = { n, i -> n.getChild(i, 0) }): String {
        if (!rootEdge || length > MAX_READS) return "cold=out_of_scope"
        val started = now()
        fun canRead() = allowRead() && now() - started < BUDGET_MS
        if (!canRead()) return "cold=budget"
        return try {
            val anchor = expected(target) ?: return "cold=missing_reference"
            if (windowId < 0 || anchor.windowId != windowId || duplicate.windowId != windowId)
                return "cold=window_changed"
            val pkg = anchor.packageName?.toString()
            if (pkg.isNullOrBlank() || duplicate.packageName?.toString() != pkg) return "cold=package_changed"
            ColdCycleCheck.run(enabled, setEnabled, onRestoreFailure) {
                if (!canRead()) return@run "cold=budget"
                val root = rootAt(windowId) ?: return@run "cold=missing_root"
                try {
                    if (!canRead()) return@run "cold=budget"
                    if (root.windowId != windowId || root.packageName?.toString() != pkg)
                        return@run "cold=window_changed"
                    if (root != anchor || !sameShape(root, anchor) ||
                        (!root.uniqueId.isNullOrBlank() && !anchor.uniqueId.isNullOrBlank() && root.uniqueId != anchor.uniqueId))
                        return@run "cold=root_changed"
                    walk(root, expected, ::canRead, now, childAt, pkg)
                } finally {
                    root.recycle()
                }
            } + " cold_ms=${now() - started}"
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            "cold=unavailable"
        }
    }

    // Called synchronously while the cold closing child and its ancestors are still owned.
    // No old node is a source for a child lookup or an identity reference in this pass.
    private fun live(hit: AccessibilityNodeInfo, path: List<AccessibilityNodeInfo>, pkg: String,
                     allowRead: () -> Boolean, childAt: (AccessibilityNodeInfo, Int) -> AccessibilityNodeInfo?): String {
        var reads = 0
        var checked = 0
        var firstDiff = 0
        var identity = 0
        var shape = 0
        var geometry = 0
        var novel = 0
        var visible = 0
        var controls = 0
        var leaves = 0
        var depth = 0
        var repeats = 0
        val owned = ArrayList<AccessibilityNodeInfo>(MAX_READS)
        val seen = LinkedHashSet(path)
        fun finish(status: String) = "live=$status live_reads=$reads live_checked=$checked live_diff=$firstDiff" +
            " live_id=$identity live_shape=$shape live_rect=$geometry new_nodes=$novel new_visible=$visible" +
            " new_controls=$controls new_leaves=$leaves new_depth=$depth rejoined=$repeats"
        // Once an identity differs, only count previously unseen same-window nodes. Do not
        // read text, perform actions, or follow any edge back into the already visited set.
        fun sample(node: AccessibilityNodeInfo, level: Int) {
            novel++
            depth = maxOf(depth, level)
            if (node.childCount == 0) leaves++
            if (node.isVisibleToUser) {
                visible++
                if (node.isClickable || node.isScrollable || node.isEditable) controls++
            }
        }
        fun valid(node: AccessibilityNodeInfo) = node.windowId == windowId && node.packageName?.toString() == pkg
        fun read(parent: AccessibilityNodeInfo, slot: Int): AccessibilityNodeInfo? {
            reads++
            val child = childAt(parent, slot) ?: return null
            if (child !== hit && path.none { it === child } && owned.none { it === child }) owned.add(child)
            return child
        }
        try {
            var current = hit
            for ((i, step) in steps.withIndex()) {
                if (!allowRead()) return finish("budget")
                if (step.slot !in 0 until current.childCount) return finish("slot_missing")
                val child = read(current, step.slot) ?: return finish("missing_child")
                if (!allowRead()) return finish("budget")
                if (!valid(child)) return finish("scope_changed")
                val reference = path[(i + 1) % path.size]
                val bit = 1 shl i
                if (child == reference) identity = identity or bit
                if (sameShape(child, reference)) shape = shape or bit
                if (Rect().also { child.getBoundsInScreen(it) } == Rect().also { reference.getBoundsInScreen(it) })
                    geometry = geometry or bit
                checked++
                if (child == reference) {
                    if ((shape and bit) == 0 || (!child.uniqueId.isNullOrBlank() && !reference.uniqueId.isNullOrBlank() &&
                            child.uniqueId != reference.uniqueId)) {
                        firstDiff = checked
                        return finish("metadata_changed")
                    }
                    current = child
                    continue
                }
                firstDiff = checked
                if (!seen.add(child)) { repeats++; return finish("ancestor") }
                val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
                sample(child, 1)
                queue.addLast(child to 1)
                var limited = false
                while (queue.isNotEmpty()) {
                    val (parent, level) = queue.removeFirst()
                    if (level >= 4) { if (parent.childCount > 0) limited = true; continue }
                    if (parent.childCount > 3) limited = true
                    for (slot in 0 until minOf(parent.childCount, 3)) {
                        if (reads >= MAX_READS) return finish("sample_limit")
                        if (!allowRead()) return finish("budget")
                        val item = read(parent, slot) ?: return finish("missing_child")
                        if (!allowRead()) return finish("budget")
                        if (!valid(item)) return finish("scope_changed")
                        if (!seen.add(item)) { repeats++; continue }
                        sample(item, level + 1)
                        queue.addLast(item to (level + 1))
                    }
                }
                return finish(if (limited) "sample_limit" else "branch")
            }
            return finish("path_repeated")
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            return finish("unavailable")
        } finally {
            owned.forEach { runCatching { it.recycle() } }
        }
    }

    private fun walk(origin: AccessibilityNodeInfo, expected: (Int) -> AccessibilityNodeInfo?,
                     allowRead: () -> Boolean, now: () -> Long,
                     childAt: (AccessibilityNodeInfo, Int) -> AccessibilityNodeInfo?, pkg: String? = null): String {
        val start = now()
        var reads = 0
        var checked = 0
        var identity = 0
        var shape = 0
        var geometry = 0
        var uidKnown = 0
        var uidSame = 0
        var firstDiff = 0
        var current = origin
        var closes = "na"
        var matchesHit = "na"
        val path = arrayListOf(origin)
        var continuation = "live=skipped"
        fun finish(reason: String) = if (pkg != null)
            "cold=$reason cold_reads=$reads cold_checked=$checked cold_diff=$firstDiff" +
                " cold_id=$identity cold_shape=$shape cold_rect=$geometry cold_uid_known=$uidKnown" +
                " cold_uid_same=$uidSame closes=$closes hit_shape=$matchesHit $continuation"
        else "probe=$reason anchor=$target len=$length reads=$reads checked=$checked" +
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
                current = next
                path.add(next)
                if (!allowRead() || now() - start >= BUDGET_MS) return finish("budget")
                if (next.windowId != windowId) return finish("window_changed")
                if (pkg != null) {
                    if (next.packageName?.toString() != pkg || reference.packageName?.toString() != pkg)
                        return finish("package_changed")
                    if (checked + 1 == length) {
                        closes = (next == origin).toString()
                        matchesHit = sameShape(next, duplicate).toString()
                    }
                }
                val bit = 1 shl checked
                if (next == reference) identity = identity or bit
                if (sameShape(next, reference)) shape = shape or bit
                if (Rect().also { next.getBoundsInScreen(it) } == Rect().also { reference.getBoundsInScreen(it) })
                    geometry = geometry or bit
                val a = next.uniqueId
                val b = reference.uniqueId
                if (!a.isNullOrBlank() && !b.isNullOrBlank()) {
                    uidKnown = uidKnown or bit
                    if (a == b) uidSame = uidSame or bit
                }
                checked++
                if (pkg != null && checked == length && next == origin) {
                    // Preserve all freshly fetched ancestors until this synchronous sample returns.
                    continuation = live(next, path.subList(0, length), pkg, allowRead, childAt)
                }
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
            for (i in 1 until path.size) {
                val item = path[i]
                if ((0 until i).none { path[it] === item }) runCatching { item.recycle() }
            }
        }
    }

    override fun close() { runCatching { duplicate.recycle() } }
}
