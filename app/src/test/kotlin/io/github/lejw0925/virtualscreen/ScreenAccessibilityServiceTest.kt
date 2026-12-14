package io.github.lejw0925.virtualscreen

import android.app.Application
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import io.github.lejw0925.virtualscreen.core.ScreenAccessibilityService
import io.github.lejw0925.virtualscreen.core.NodeCycleEvidence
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
