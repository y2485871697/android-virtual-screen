package io.github.lejw0925.virtualscreen

import android.app.Application
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import io.github.lejw0925.virtualscreen.core.ScreenAccessibilityService
import io.github.lejw0925.virtualscreen.core.NodeCycleEvidence
import io.github.lejw0925.virtualscreen.core.CyclePathProbe
import io.github.lejw0925.virtualscreen.core.ColdCycleCheck
import org.robolectric.shadows.ShadowLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowAccessibilityNodeInfo
import org.robolectric.shadows.ShadowAccessibilityWindowInfo
import org.robolectric.shadow.api.Shadow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class ScreenAccessibilityServiceTest {
    @Before fun setMainDispatcher() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    @After fun resetMainDispatcher() { Dispatchers.resetMain() }

    @Test fun capturesOnlyRequestedDisplayAndPreservesWindowOwnership() = runBlocking {
        val service = Robolectric.buildService(ScreenAccessibilityService::class.java).create().get()
        val appRoot = node("app root", "fixture")
        val dialogRoot = node("dialog root", "fixture")
        val phoneRoot = node("phone root", "phone.app")
        val appWindow = window(11, 7, AccessibilityWindowInfo.TYPE_APPLICATION, 1, appRoot, focused = true, active = true)
        val dialogWindow = window(12, 7, AccessibilityWindowInfo.TYPE_SYSTEM, 2, dialogRoot)
        val phoneWindow = window(13, 0, AccessibilityWindowInfo.TYPE_APPLICATION, 3, phoneRoot)
        shadowOf(service).setWindowsOnDisplay(7, listOf(dialogWindow, appWindow, phoneWindow))

        val snapshot = service.snapshot(7, "obs")

        assertEquals(2, snapshot.windows.size)
        assertEquals(listOf(11, 12), snapshot.windows.map { it.id })
        assertEquals(2, snapshot.nodes.size)
        assertTrue(snapshot.nodes.all { it.windowId in setOf(11, 12) })
        assertFalse(snapshot.nodes.any { it.packageName == "phone.app" })
        assertEquals(11, snapshot.windows.first().id)
        assertTrue(snapshot.windows.first().focused)
        assertTrue(snapshot.windows.first().active)
        service.onDestroy()
    }

    @Test fun reportsExpandedNodeBudgetAndEveryAppliedLimit() = runBlocking {
        val service = Robolectric.buildService(ScreenAccessibilityService::class.java).create().get()
        val windows = (0 until 6).map { windowIndex ->
            val root = node("root $windowIndex", "fixture")
            val rootShadow = Shadow.extract(root) as ShadowAccessibilityNodeInfo
            repeat(999) { index -> rootShadow.addChild(node("item $windowIndex-$index", "fixture")) }
            window(11 + windowIndex, 7, AccessibilityWindowInfo.TYPE_APPLICATION, windowIndex, root)
        }
        shadowOf(service).setWindowsOnDisplay(7, windows)

        val snapshot = service.snapshot(7, "obs")

        assertEquals(5000, snapshot.nodes.size)
        assertTrue(snapshot.truncated)
        assertTrue("node_limit" in snapshot.truncationReasons)
        assertTrue(snapshot.truncationReasons.all { it in setOf("node_limit", "time_limit") })
        assertEquals(5000, snapshot.nodeLimit)
        assertEquals(100, snapshot.depthLimit)
        assertEquals(1000, snapshot.childLimit)
        assertTrue(snapshot.timeBudgetMs > 0)
        service.onDestroy()
    }

    @Test fun recordsDepthTruncationReason() = runBlocking {
        val service = Robolectric.buildService(ScreenAccessibilityService::class.java).create().get()
        val root = node("root", "fixture")
        var parent = root
        repeat(101) { index ->
            val child = node("chain $index", "fixture")
            (Shadow.extract(parent) as ShadowAccessibilityNodeInfo).addChild(child)
            parent = child
        }
        shadowOf(service).setWindowsOnDisplay(7, listOf(window(11, 7, AccessibilityWindowInfo.TYPE_APPLICATION, 1, root)))

        val snapshot = service.snapshot(7, "obs")

        assertTrue(snapshot.truncated)
        assertTrue("depth_limit" in snapshot.truncationReasons)
        assertEquals(5000, snapshot.nodeLimit)
        service.onDestroy()
    }

    @Test fun recordsPerNodeChildLimit() = runBlocking {
        val service = Robolectric.buildService(ScreenAccessibilityService::class.java).create().get()
        val root = node("root", "fixture")
        val rootShadow = Shadow.extract(root) as ShadowAccessibilityNodeInfo
        repeat(1001) { index -> rootShadow.addChild(node("item $index", "fixture")) }
        shadowOf(service).setWindowsOnDisplay(7, listOf(window(11, 7, AccessibilityWindowInfo.TYPE_APPLICATION, 1, root)))

        val snapshot = service.snapshot(7, "obs")

        assertEquals(1001, snapshot.nodes.size)
        assertTrue(snapshot.truncated)
        assertEquals(listOf("child_limit"), snapshot.truncationReasons)
        service.onDestroy()
    }

    @Test fun protectsAgainstAccessibilityNodeCycles() = runBlocking {
        val service = Robolectric.buildService(ScreenAccessibilityService::class.java).create().get()
        val root = node("root", "fixture")
        val child = node("child", "fixture")
        (Shadow.extract(root) as ShadowAccessibilityNodeInfo).addChild(child)
        (Shadow.extract(child) as ShadowAccessibilityNodeInfo).addChild(root)
        shadowOf(service).setWindowsOnDisplay(7, listOf(window(11, 7, AccessibilityWindowInfo.TYPE_APPLICATION, 1, root)))

        val snapshot = service.snapshot(7, "obs")

        assertEquals(2, snapshot.nodes.size)
        assertTrue(snapshot.truncated)
        assertTrue("cycle_detected" in snapshot.truncationReasons)
        val report = ShadowLog.getLogsForTag("DaiyuScreenCycle").last().msg
        assertTrue(report, report.contains("hits=1 sampled=1 collected=2"))
        assertTrue(report, report.contains("depth=3 parent=1 slot=0 target=0 target_depth=1 back=2 edge=parent"))
        assertTrue(report, report.contains("probe="))
        assertFalse(report.contains("fixture"))
        service.onDestroy()
    }

    @Test fun skipsOnlyTheBackEdgeAndStillVisitsTheFollowingSibling() = runBlocking {
        val service = Robolectric.buildService(ScreenAccessibilityService::class.java).create().get()
        val root = node("private-root", "private-app")
        val nested = node("private-nested", "private-app")
        val branch = node("private-branch", "private-app")
        val other = node("private-other", "private-app")
        (Shadow.extract(root) as ShadowAccessibilityNodeInfo).addChild(nested)
        (Shadow.extract(nested) as ShadowAccessibilityNodeInfo).addChild(branch)
        (Shadow.extract(branch) as ShadowAccessibilityNodeInfo).addChild(root)
        (Shadow.extract(root) as ShadowAccessibilityNodeInfo).addChild(other)
        shadowOf(service).setWindowsOnDisplay(7, listOf(window(11, 7, AccessibilityWindowInfo.TYPE_APPLICATION, 1, root)))
        val result = service.snapshot(7, "private-observation")
        assertTrue(result.truncated)
        assertEquals(listOf("cycle_detected"),result.truncationReasons)
        assertEquals(4,result.nodes.size)
        assertEquals("private-other",result.nodes.last().text)
        val report = ShadowLog.getLogsForTag("DaiyuScreenCycle").last().msg
        assertTrue(report, report.contains("depth=4 parent=2 slot=0 target=0 target_depth=1 back=3 edge=ancestor"))
        assertFalse(report.contains("private-"))
        service.onDestroy()
    }

    @Test fun samplesAreBoundedAndDoNotExposeIdsTextOrCoordinates() {
        val node = node("private-text", "private-app").apply {
            className = "private-class"; viewIdResourceName = "private-resource"
            uniqueId = "private-uid"; contentDescription = "private-label"
            setBoundsInScreen(Rect(71,81,12345,67890))
        }
        val cycles = NodeCycleEvidence()
        assertEquals(null, cycles.summary(1,0))
        repeat(20) { cycles.record(linkedSetOf(node),intArrayOf(13),node,it) }
        val report = checkNotNull(cycles.summary(15,34))
        assertTrue(report.startsWith("hits=20 sampled=4 collected=15 elapsed_ms=34"))
        assertTrue(report.contains("parent=13 slot=3 target=13 target_depth=1 back=1 edge=self ref=true"))
        assertFalse(report.contains("slot=4")); assertTrue(report.length < 2048)
        assertFalse(report.contains("private-")); assertFalse(report.contains("12345"))
    }

    @Test fun structurallyIdenticalSiblingsDoNotProduceCycleEvidence() = runBlocking {
        val service = Robolectric.buildService(ScreenAccessibilityService::class.java).create().get()
        val root = node("root", "fixture")
        val before = ShadowLog.getLogsForTag("DaiyuScreenCycle").size
        repeat(3) { (Shadow.extract(root) as ShadowAccessibilityNodeInfo).addChild(node("row", "fixture")) }
        shadowOf(service).setWindowsOnDisplay(7, listOf(window(11, 7, AccessibilityWindowInfo.TYPE_APPLICATION, 1, root)))
        val result = service.snapshot(7,"obs")
        assertFalse(result.truncated); assertEquals(4,result.nodes.size)
        assertEquals(before,ShadowLog.getLogsForTag("DaiyuScreenCycle").size)
        service.onDestroy()
    }

    private fun inWindow(id: Int = 11): AccessibilityNodeInfo {
        val value = node("private-text", "private-package")
        val window = window(id, 7, AccessibilityWindowInfo.TYPE_APPLICATION, 1, null)
        (Shadow.extract(value) as ShadowAccessibilityNodeInfo).setAccessibilityWindowInfo(window)
        value.className = "private-class"
        value.viewIdResourceName = "private-resource"
        return value
    }

    // Robolectric implements the one-argument getChild; production uses the non-prefetch overload.
    private fun ring(size: Int, test: (CyclePathProbe, List<AccessibilityNodeInfo>) -> Unit) {
        val nodes = List(size) { inWindow() }
        val slots = IntArray(size)
        for (i in nodes.indices) {
            val parent = Shadow.extract(nodes[i]) as ShadowAccessibilityNodeInfo
            if (i % 2 == 0) parent.addChild(inWindow())
            slots[(i+1) % size] = nodes[i].childCount
            parent.addChild(nodes[(i+1) % size])
        }
        val probe = checkNotNull(CyclePathProbe.capture(LinkedHashSet(nodes), IntArray(size) { it },
            slots, nodes.first(), slots.first(), 11))
        probe.use { test(it,nodes) }
    }

    @Test fun probeChecksSixOriginalSlotsIncludingTheClosingEdge() = ring(6) { probe,nodes ->
        val seen = mutableListOf<Int>()
        val result = probe.compare({ nodes[it] }, { true }, { 0L }) { item,slot ->
            seen += slot; item.getChild(slot)
        }
        assertEquals(listOf(1,0,1,0,1,0),seen)
        assertTrue(result,result.contains("probe=path_repeated anchor=0 len=6 reads=6 checked=6"))
        assertTrue(result,result.contains("id_mask=63 shape_mask=63 rect_mask=63"))
        assertFalse(result.contains("private-"))
    }

    @Test fun probeDetectsIdentityAndStructureDifferencesWithoutExposingContents() = ring(6) { probe,nodes ->
        val result = probe.compare({ nodes[it] }, { true }, { 0L }) { _,_ -> inWindow().apply {
            className = "private-different"; uniqueId = "private-uid"; isScrollable = true
        } }
        assertTrue(result,result.contains("probe=diverged")); assertTrue(result,result.contains("first_diff=1"))
        assertTrue(result,result.contains("reads=1 checked=1 id_mask=0 shape_mask=0"))
        assertFalse(result.contains("private-"))
    }

    @Test fun probeDoesNotTreatGeometryAloneAsDifferentIdentity() = ring(2) { probe,nodes ->
        val result = probe.compare({ nodes[it] }, { true }, { 0L }) { item,slot ->
            item.getChild(slot)?.apply { setBoundsInScreen(Rect(12,15,3456,7890)) }
        }
        assertTrue(result,result.contains("probe=path_repeated"))
        assertTrue(result,result.contains("id_mask=3 shape_mask=3 rect_mask=0"))
        assertFalse(result.contains("3456"))
    }

    @Test fun probeNeverReadsPastEightEdgesOrClaimsPartialPathIsComplete() = ring(10) { probe,nodes ->
        var reads = 0
        val result = probe.compare({ nodes[it] }, { true }, { 0L }) { item,slot -> reads++; item.getChild(slot) }
        assertEquals(8, reads); assertTrue(result,result.contains("probe=prefix_only"))
    }

    @Test fun probeStopsAtForeignWindowMissingChildAndBudgetWithoutFurtherReads() = ring(6) { probe,nodes ->
        var reads = 0
        val foreign = probe.compare({ nodes[it] }, { true }, { 0L }) { _,_ -> reads++; inWindow(12) }
        assertTrue(foreign,foreign.contains("probe=window_changed")); assertEquals(1,reads)
        val missing = probe.compare({ nodes[it] }, { true }, { 0L }) { _,_ -> reads++; null }
        assertTrue(missing,missing.contains("probe=missing_child")); assertEquals(2,reads)
        val denied = probe.compare({ nodes[it] }, { false }, { 0L }) { _,_ -> reads++; null }
        assertTrue(denied,denied.contains("probe=budget")); assertEquals(2,reads)
        var clock = 0L
        val late = probe.compare({ nodes[it] }, { true }, { clock }) { item,slot ->
            clock += CyclePathProbe.BUDGET_MS; reads++; item.getChild(slot)
        }
        assertTrue(late,late.contains("probe=budget")); assertEquals(3,reads)
    }

    @Test fun probePreservesCancellationAndRedactsFailures() = ring(3) { probe,nodes ->
        val failure = probe.compare({ nodes[it] }, { true }, { 0L }) { _,_ -> error("private-failure") }
        assertTrue(failure.contains("probe=unavailable")); assertFalse(failure.contains("private-"))
        val cancellation = runCatching {
            probe.compare({ nodes[it] }, { throw kotlinx.coroutines.CancellationException("stop") })
        }.exceptionOrNull()
        assertTrue(cancellation is kotlinx.coroutines.CancellationException)
    }

    @Test fun coldReplaysSixSlotsFromFreshRootAndRestoresCache() = ring(6) { probe,nodes ->
        var enabled = true
        val changes = mutableListOf<Boolean>()
        val slots = mutableListOf<Int>()
        val report = probe.cold({ nodes[it] }, { true }, { enabled },
            { enabled = it; changes += it; true }, { error("restore") },
            { id -> assertFalse(enabled); assertEquals(11, id); AccessibilityNodeInfo.obtain(nodes.first()) },
            { 0L }) { n,i -> assertFalse(enabled); slots += i; n.getChild(i) }
        assertEquals(listOf(false,true), changes)
        assertTrue(enabled)
        assertEquals(listOf(1,0,1,0,1,0,1,0,1,0,1,0), slots)
        assertTrue(report, report.contains("cold=path_repeated cold_reads=6 cold_checked=6 cold_diff=0"))
        assertTrue(report, report.contains("closes=true hit_shape=true live=path_repeated live_reads=6"))
        assertTrue(report, report.contains("restore=ok"))
        assertFalse(report.contains("private-"))
    }

    @Test fun liveClassifiesDifferentLeafAfterSuccessfulRootReplay() = ring(3) { probe,nodes ->
        var enabled = true
        var reads = 0
        val report = probe.cold({ nodes[it] }, { true }, { enabled }, { enabled = it; true }, {},
            { AccessibilityNodeInfo.obtain(nodes.first()) }, { 0L }) { node,i ->
            assertFalse(enabled)
            if (++reads == 4) inWindow() else node.getChild(i)
        }
        assertTrue(enabled); assertEquals(4, reads)
        assertTrue(report, report.contains("cold=path_repeated"))
        assertTrue(report, report.contains("live=branch live_reads=1 live_checked=1 live_diff=1"))
    }

    @Test fun coldCanDisproveClosingEdgeWithoutPublishingTheReplacement() = ring(3) { probe,nodes ->
        var enabled = true
        var reads = 0
        val report = probe.cold({ nodes[it] }, { true }, { enabled }, { enabled = it; true }, {},
            { AccessibilityNodeInfo.obtain(nodes.first()) }, { 0L }) { n,i ->
            if (++reads == 3) inWindow() else n.getChild(i)
        }
        assertTrue(enabled)
        assertTrue(report, report.contains("cold=diverged cold_reads=3 cold_checked=3 cold_diff=3"))
        assertTrue(report, report.contains("closes=false"))
        assertEquals(3, reads); assertTrue(report, report.contains("live=skipped"))
        assertFalse(report.contains("private-"))
    }

    @Test fun coldRejectsWrongWindowPackageOrChangedRootBeforeAnyChild() = ring(2) { probe,nodes ->
        var enabled = true
        fun check(root: AccessibilityNodeInfo, status: String) {
            val report = probe.cold({ nodes[it] }, { true }, { enabled }, { enabled = it; true }, {},
                { root }, { 0L }) { _,_ -> throw AssertionError("unexpected read") }
            assertTrue(report, report.contains("cold=$status restore=ok"))
            assertTrue(enabled)
        }
        check(inWindow(12), "window_changed")
        check(inWindow().apply { packageName = "private-other" }, "window_changed")
        check(inWindow(), "root_changed")
    }

    @Test fun coldSharesSnapshotDeadlineAndHasOwnReadBudget() = ring(3) { probe,nodes ->
        var clock = 0L
        var enabled = true
        var reads = 0
        val report = probe.cold({ nodes[it] }, { true }, { enabled }, { enabled = it; true }, {},
            { AccessibilityNodeInfo.obtain(nodes.first()) }, { clock }) { n,i ->
            clock += CyclePathProbe.BUDGET_MS; reads++; n.getChild(i)
        }
        assertEquals(1, reads)
        assertTrue(report, report.contains("cold=budget")); assertTrue(enabled)
        val late = probe.cold({ nodes[it] }, { false }, { throw AssertionError() }, { false }, {}, { null })
        assertEquals("cold=budget", late)
    }

    @Test fun coldSkipsLongPathsWithoutTouchingTheCache() = ring(9) { probe,nodes ->
        val report = probe.cold({ nodes[it] }, { true }, { throw AssertionError() }, { false }, {}, { null })
        assertEquals("cold=out_of_scope", report)
    }

    @Test fun coldPreservesOffStateAndRejectsUnconfirmedDisable() {
        val off = ColdCycleCheck.run({ false }, { throw AssertionError() }, {}) { throw AssertionError() }
        assertEquals("cold=cache_off restore=unchanged", off)
        val writes = mutableListOf<Boolean>()
        val refused = ColdCycleCheck.run({ true }, { writes += it; true }, {}) { throw AssertionError() }
        assertEquals("cold=disable_failed restore=ok", refused)
        assertEquals(listOf(false, true), writes)
    }

    @Test fun coldRestoresAfterCancellationOrPartialSetterFailure() {
        var enabled = true
        val cancellation = runCatching {
            ColdCycleCheck.run({ enabled }, { enabled = it; true }, {}) {
                assertFalse(enabled); throw kotlinx.coroutines.CancellationException("cancelled")
            }
        }.exceptionOrNull()
        assertTrue(cancellation is kotlinx.coroutines.CancellationException); assertTrue(enabled)
        val error = ColdCycleCheck.run({ enabled }, { enabled = it; if (!it) error("private-message"); true }, {}) {
            throw AssertionError()
        }
        assertEquals("cold=unavailable restore=ok", error); assertTrue(enabled)
    }

    @Test fun coldReportsRestoreFailureEvenIfReadThrows() {
        var enabled = true
        var blocked = false
        val result = ColdCycleCheck.run({ enabled }, { if (it) error("private-restore"); enabled = it; true },
            { blocked = true }) { error("private-read") }
        assertTrue(blocked)
        assertEquals("cold=unavailable restore=failed", result)
    }

    @Test fun liveStartsAtExactClosingObjectAndCountsOnlyVisibleControls() = ring(6) { probe,nodes ->
        var enabled = true
        var reads = 0
        var hit: AccessibilityNodeInfo? = null
        val branch = inWindow()
        val leaf = inWindow().apply { isVisibleToUser = true; isClickable = true }
        (Shadow.extract(branch) as ShadowAccessibilityNodeInfo).addChild(leaf)
        val report = probe.cold({ nodes[it] }, { true }, { enabled }, { enabled = it; true }, {},
            { AccessibilityNodeInfo.obtain(nodes.first()) }, { 0L }) { n,i ->
            assertFalse(enabled)
            when (++reads) {
                6 -> n.getChild(i).also { hit = it }
                7 -> { assertTrue(n === hit); assertEquals(1, i); branch }
                8 -> { assertTrue(n === branch); assertEquals(0, i); leaf }
                else -> n.getChild(i)
            }
        }
        assertTrue(enabled); assertEquals(8, reads)
        assertTrue(report, report.contains("live=branch live_reads=2 live_checked=1 live_diff=1"))
        assertTrue(report, report.contains("new_nodes=2")); assertTrue(report, report.contains("new_controls=1 new_leaves=1 new_depth=2"))
        assertFalse(report.contains("private-")); assertFalse(report.contains("paired="))
    }

    @Test fun liveDoesNotFollowAnEarlierAncestorOrCountItAsNovel() = ring(4) { probe,nodes ->
        var enabled = true
        var calls = 0
        val report = probe.cold({ nodes[it] }, { true }, { enabled }, { enabled = it; true }, {},
            { AccessibilityNodeInfo.obtain(nodes.first()) }, { 0L }) { n,i ->
            if (++calls == 5) AccessibilityNodeInfo.obtain(nodes[2]) else n.getChild(i)
        }
        assertTrue(enabled); assertEquals(5, calls)
        assertTrue(report, report.contains("live=ancestor")); assertTrue(report, report.contains("new_nodes=0"))
        assertTrue(report, report.contains("rejoined=1"))
    }

    @Test fun liveRejectsForeignWindowAndPackageWithoutExaminingDescendants() = ring(2) { probe,nodes ->
        for (other in listOf(inWindow(12), inWindow().apply { packageName = "private-other" })) {
            var enabled = true
            var calls = 0
            val report = probe.cold({ nodes[it] }, { true }, { enabled }, { enabled = it; true }, {},
                { AccessibilityNodeInfo.obtain(nodes.first()) }, { 0L }) { n,i ->
                if (++calls == 3) other else n.getChild(i)
            }
            assertTrue(enabled); assertEquals(3, calls)
            assertTrue(report, report.contains("live=scope_changed")); assertTrue(report, report.contains("new_nodes=0"))
            assertFalse(report.contains("private-"))
        }
    }

    @Test fun liveSharesTheColdClockAndRestoresAfterCancellation() = ring(2) { probe,nodes ->
        for (cancel in listOf(false,true)) {
            var enabled = true
            var clock = 0L
            var calls = 0
            val result = runCatching {
                probe.cold({ nodes[it] }, { true }, { enabled }, { enabled = it; true }, {},
                    { AccessibilityNodeInfo.obtain(nodes.first()) }, { clock }) { n,i ->
                    if (++calls == 1) clock = CyclePathProbe.BUDGET_MS - 1
                    if (calls == 3) {
                        if (cancel) throw kotlinx.coroutines.CancellationException("cancel")
                        clock++
                    }
                    n.getChild(i)
                }
            }
            assertTrue(enabled); assertEquals(3, calls)
            if (cancel) assertTrue(result.exceptionOrNull() is kotlinx.coroutines.CancellationException)
            else assertTrue(result.getOrThrow().contains("live=budget live_reads=1 live_checked=0"))
        }
    }

    @Test fun liveBoundsBreadthAndTotalReadsOnNovelFanout() = ring(2) { probe,nodes ->
        var enabled = true
        var reads = 0
        val report = probe.cold({ nodes[it] }, { true }, { enabled }, { enabled = it; true }, {},
            { AccessibilityNodeInfo.obtain(nodes.first()) }, { 0L }) { n,i ->
            if (++reads <= 2) n.getChild(i) else {
                assertTrue(i in 0..2)
                val fresh = inWindow()
                repeat(5) { (Shadow.extract(fresh) as ShadowAccessibilityNodeInfo).addChild(inWindow()) }
                fresh
            }
        }
        assertTrue(enabled); assertEquals(2 + CyclePathProbe.MAX_READS, reads)
        assertTrue(report, report.contains("live=sample_limit live_reads=8")); assertTrue(report, report.contains("new_nodes=8"))
    }

    @Test fun liveStopsAfterFourLevelsOfNovelNodes() = ring(2) { probe,nodes ->
        var enabled = true
        var calls = 0
        val report = probe.cold({ nodes[it] }, { true }, { enabled }, { enabled = it; true }, {},
            { AccessibilityNodeInfo.obtain(nodes.first()) }, { 0L }) { n,i ->
            if (++calls <= 2) n.getChild(i) else inWindow().also {
                (Shadow.extract(it) as ShadowAccessibilityNodeInfo).addChild(inWindow())
            }
        }
        assertTrue(enabled); assertEquals(6, calls)
        assertTrue(report, report.contains("live=sample_limit")); assertTrue(report, report.contains("new_depth=4"))
    }

    @Test fun liveDeduplicatesNewChildrenAndStopsAtBackEdges() = ring(3) { probe,nodes ->
        val branch = inWindow()
        val parent = Shadow.extract(branch) as ShadowAccessibilityNodeInfo
        repeat(3) { parent.addChild(inWindow()) }
        val leaf = inWindow()
        var enabled = true
        var calls = 0
        val report = probe.cold({ nodes[it] }, { true }, { enabled }, { enabled = it; true }, {},
            { AccessibilityNodeInfo.obtain(nodes.first()) }, { 0L }) { n,i ->
            when (++calls) {
                4 -> branch
                5, 6 -> AccessibilityNodeInfo.obtain(leaf)
                7 -> AccessibilityNodeInfo.obtain(nodes.first())
                else -> n.getChild(i)
            }
        }
        assertTrue(enabled); assertEquals(7, calls)
        assertTrue(report, report.contains("new_nodes=2")); assertTrue(report, report.contains("rejoined=2"))
    }

    @Test fun liveRedactsReadFailuresAndStopsOnMissingChildren() = ring(2) { probe,nodes ->
        for (failure in listOf(true,false)) {
            var enabled = true
            var calls = 0
            val report = probe.cold({ nodes[it] }, { true }, { enabled }, { enabled = it; true }, {},
                { AccessibilityNodeInfo.obtain(nodes.first()) }, { 0L }) { n,i ->
                if (++calls <= 2) n.getChild(i) else if (failure) error("private-read") else null
            }
            assertTrue(enabled); assertEquals(3, calls)
            assertTrue(report, report.contains(if (failure) "live=unavailable" else "live=missing_child"))
            assertFalse(report.contains("private-"))
        }
    }

    private fun node(text: String, packageName: String): AccessibilityNodeInfo =
        AccessibilityNodeInfo.obtain().apply {
            setPackageName(packageName)
            setText(text)
            setBoundsInScreen(Rect(0, 0, 100, 40))
        }

    private fun window(
        id: Int,
        displayId: Int,
        type: Int,
        layer: Int,
        root: AccessibilityNodeInfo?,
        focused: Boolean = false,
        active: Boolean = false,
    ): AccessibilityWindowInfo = AccessibilityWindowInfo.obtain().also { window ->
        val shadow = Shadow.extract(window) as ShadowAccessibilityWindowInfo
        shadow.setId(id)
        shadow.setDisplayId(displayId)
        shadow.setType(type)
        shadow.setLayer(layer)
        shadow.setTitle("Window $id")
        shadow.setFocused(focused)
        shadow.setActive(active)
        root?.let(shadow::setRoot)
    }
}
