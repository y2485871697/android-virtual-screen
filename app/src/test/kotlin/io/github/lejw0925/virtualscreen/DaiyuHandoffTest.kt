package io.github.lejw0925.virtualscreen

import android.app.Application
import io.github.lejw0925.virtualscreen.ui.viewerDarkIcons
import io.github.lejw0925.virtualscreen.ui.viewerInactiveStage
import io.github.lejw0925.virtualscreen.ui.LiveDisplayView
import io.github.lejw0925.virtualscreen.ui.ViewerInputGate
import io.github.lejw0925.virtualscreen.ui.immersiveViewer
import io.github.lejw0925.virtualscreen.backend.*
import io.github.lejw0925.virtualscreen.core.*
import io.github.lejw0925.virtualscreen.mcp.McpToolRegistry
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class) @Config(sdk=[34],application=Application::class)
class DaiyuHandoffTest {
    @Test fun viewerStatusIconsFollowTopStripNotPageBody() {
        val frame = android.graphics.Bitmap.createBitmap(120,240,android.graphics.Bitmap.Config.ARGB_8888)
        try {
            frame.eraseColor(android.graphics.Color.BLACK)
            for (x in 0 until frame.width) for (y in 0 until 12) frame.setPixel(x,y,android.graphics.Color.WHITE)
            assertTrue(viewerDarkIcons(frame,120,240,12))
            frame.eraseColor(android.graphics.Color.WHITE)
            for (x in 0 until frame.width) for (y in 0 until 12) frame.setPixel(x,y,android.graphics.Color.BLACK)
            assertFalse(viewerDarkIcons(frame,120,240,12))
        } finally { frame.recycle() }
    }
    @Test fun viewerStatusIconsRespectLetterboxAndMissingFrame() {
        val frame = android.graphics.Bitmap.createBitmap(120,120,android.graphics.Bitmap.Config.ARGB_8888)
        frame.eraseColor(android.graphics.Color.WHITE)
        try {
            assertFalse(viewerDarkIcons(frame,120,240,12))
            assertTrue(viewerDarkIcons(frame,120,120,12))
            assertFalse(viewerDarkIcons(null,120,240,12))
            assertFalse(viewerDarkIcons(frame,0,0,0))
        } finally { frame.recycle() }
        assertFalse(viewerDarkIcons(frame,120,120,12))
    }
    @Test fun viewerDiagnosticDistinguishesEveryInactiveGateWithoutAdmittingInput() {
        assertEquals("inactive_disposed", viewerInactiveStage(true,false,false))
        assertEquals("inactive_missing_session", viewerInactiveStage(false,true,false))
        assertEquals("inactive_unbound", viewerInactiveStage(false,false,false))
        assertEquals("inactive_not_started", viewerInactiveStage(false,false,true))
        assertNull(viewerInactiveStage(false,true,true))
    }

    @Test fun viewerImmersiveOnlyForActiveFullScreenDisplay() {
        assertTrue(immersiveViewer(true,false,false,false))
        assertFalse(immersiveViewer(false,false,false,false))
        assertFalse(immersiveViewer(true,true,false,false))
        assertFalse(immersiveViewer(true,false,true,false))
        assertFalse(immersiveViewer(true,false,false,true))
    }
    @Test fun viewerReattachReopensInputWithoutAcceptingOldDownEvents() {
        val gate = ViewerInputGate()
        assertFalse(gate.accepts(1))
        gate.update(true,10); assertTrue(gate.accepts(10))
        gate.block(); assertFalse(gate.accepts(110))
        gate.update(true,120); assertFalse(gate.accepts(119)); assertTrue(gate.accepts(120))
        gate.update(true,130); assertTrue(gate.accepts(125))
        gate.update(false,140); assertFalse(gate.accepts(150))
    }
    @Test fun viewerUsesAllPixelsAndMapsBothCorners() {
        val settings = AppSettings(RuntimeEnvironment.getApplication())
        settings.setViewerSize(1216,2640)
        val display = settings.configForViewer()
        assertEquals(1216,display.width); assertEquals(2640,display.height)
        val viewport = checkNotNull(VirtualScreenViewport.fit(1216,2640,display.width,display.height))
        assertEquals(VirtualScreenViewport.Point(0,0),viewport.toDisplay(0f,0f))
        assertEquals(VirtualScreenViewport.Point(1215,2639),viewport.toDisplay(1215f,2639f))
        settings.update { it.copy(fitViewer=false) }
        assertEquals(settings.flow.value.config,settings.configForViewer())
    }
    private fun withPreview(block: (LiveDisplayView, List<BackendOperation>) -> Unit) {
        val renderer = LiveDisplayView(RuntimeEnvironment.getApplication())
        val frame = android.graphics.Bitmap.createBitmap(80,160,android.graphics.Bitmap.Config.ARGB_8888)
        val delivered = mutableListOf<BackendOperation>()
        renderer.layout(0,0,80,160)
        renderer.onManualDown = { "fixture" }
        renderer.onCompatibilityInput = { delivered += it }
        try {
            renderer.setTarget("viewer",null,LiveGeometry(80,160,0),frame)
            block(renderer,delivered)
        } finally { renderer.dispose(); frame.recycle() }
    }
    private fun touch(view: LiveDisplayView, action: Int, y: Float = 75f, down: Long = android.os.SystemClock.uptimeMillis()) {
        val event=android.view.MotionEvent.obtain(down,android.os.SystemClock.uptimeMillis(),action,40f,y,0)
        try { view.dispatchTouchEvent(event) } finally { event.recycle() }
    }
    private fun tapPreview(view: LiveDisplayView) {
        val down=android.os.SystemClock.uptimeMillis()
        touch(view,android.view.MotionEvent.ACTION_DOWN,down=down)
        touch(view,android.view.MotionEvent.ACTION_UP,down=down)
    }
    @Test fun viewerLateCleanupCannotStopReplacementOrSwallowNextTap() = withPreview { view, delivered ->
        val old = checkNotNull(view.beginPreview())
        val current = checkNotNull(view.beginPreview())
        view.endPreview(old)
        tapPreview(view); assertEquals(1,delivered.size); assertTrue(delivered.single() is BackendOperation.Tap)
        view.endPreview(current)
        tapPreview(view); assertEquals(1,delivered.size)
    }
    @Test fun viewerSupersededStopDuringSwipeDoesNotCancelCurrentGesture() = withPreview { view, delivered ->
        val old = checkNotNull(view.beginPreview())
        val current = checkNotNull(view.beginPreview())
        val down=android.os.SystemClock.uptimeMillis()
        touch(view,android.view.MotionEvent.ACTION_DOWN,120f,down)
        view.endPreview(old)
        touch(view,android.view.MotionEvent.ACTION_MOVE,80f,down)
        touch(view,android.view.MotionEvent.ACTION_UP,25f,down)
        assertTrue(delivered.single() is BackendOperation.Swipe)
        view.endPreview(current)
    }
    @Test fun viewerRealStopCancelsGestureAndDelayedDuplicateDoesNotStopRestart() = withPreview { view, delivered ->
        val first = checkNotNull(view.beginPreview())
        var cancelled = 0
        view.onManualComplete = { cancelled++ }
        touch(view,android.view.MotionEvent.ACTION_DOWN)
        view.endPreview(first); assertEquals(1,cancelled)
        val next = checkNotNull(view.beginPreview())
        view.endPreview(first)
        touch(view,android.view.MotionEvent.ACTION_UP); assertTrue(delivered.isEmpty())
        tapPreview(view); assertEquals(1,delivered.size)
        view.endPreview(next); view.endPreview(next)
        tapPreview(view); assertEquals(1,delivered.size); assertEquals(1,cancelled)
    }
    @Test fun viewerDisposeInvalidatesOutstandingOwnersAndForbidsRestart() = withPreview { view, delivered ->
        val first = checkNotNull(view.beginPreview())
        val last = checkNotNull(view.beginPreview())
        view.dispose(); view.endPreview(first); view.endPreview(last)
        assertNull(view.beginPreview()); tapPreview(view); assertTrue(delivered.isEmpty())
    }
    @Test fun viewerCompatibilityTapWorksAfterResumeAndIsBlockedWhenPaused() = withPreview { view, operations ->
        val first=checkNotNull(view.beginPreview()); tapPreview(view); assertEquals(1,operations.size)
        view.endPreview(first); tapPreview(view); assertEquals(1,operations.size)
        val next=checkNotNull(view.beginPreview()); tapPreview(view); assertEquals(2,operations.size)
        assertTrue(operations.all { it is BackendOperation.Tap && it.x==40 && it.y==75 })
        view.endPreview(next)
    }
    @Test fun viewerLiveRebindDoesNotPermanentlyBlockAnAlreadyLiveRenderer() {
        val view = LiveDisplayView(RuntimeEnvironment.getApplication())
        val channel = LiveDisplayChannel("test", android.os.Binder())
        val type = LiveDisplayView::class.java
        fun field(name:String) = type.getDeclaredField(name).apply { isAccessible = true }
        val publish = type.getDeclaredMethod("setLive",Boolean::class.javaPrimitiveType).apply { isAccessible = true }
        try {
            view.setTarget("viewer",channel,LiveGeometry(80,160,0),null)
            val old=checkNotNull(view.beginPreview())
            field("ready").setBoolean(view,true)
            publish.invoke(view,true)
            val gate=field("inputGate").get(view) as ViewerInputGate
            assertTrue(gate.accepts(android.os.SystemClock.uptimeMillis()))
            gate.block(); assertFalse(gate.accepts(android.os.SystemClock.uptimeMillis()))
            publish.invoke(view,true)
            assertTrue(gate.accepts(android.os.SystemClock.uptimeMillis()))
            val current=checkNotNull(view.beginPreview())
            view.endPreview(old); assertTrue(gate.accepts(android.os.SystemClock.uptimeMillis()))
            view.endPreview(current); assertFalse(gate.accepts(android.os.SystemClock.uptimeMillis()))
        } finally { view.dispose() }
    }

    private val root = FakeBackend(BackendKind.ROOT)
    private val manager = VirtualScreenSessionManager(RuntimeEnvironment.getApplication(), root, FakeBackend(BackendKind.SHIZUKU))
    private val lease = (manager.acquireLease("agent") as LeaseDecision.Granted).lease
    private suspend fun open(): String {
        val result = manager.create(lease.owner, lease.token, pipHandoff = true)
        assertTrue(manager.startingPreview())
        manager.previewVisibility(true)
        assertEquals("remote", manager.handoffState("agent"))
        return checkNotNull(result.sessionId)
    }
    @Test fun fullScreenBlocksAndPipRotatesLeaseInvalidatingOldInputs() = runBlocking {
        val session = open()
        val old = manager.observe("agent",lease.token).getOrThrow().values["observation_id"] as String
        manager.beginPhoneSession("viewer")
        assertFalse(manager.observe("agent",lease.token).isSuccess)
        assertEquals("phone",manager.handoffState("agent"))
        val waiter = async(start=CoroutineStart.UNDISPATCHED) { manager.awaitHandback("agent",session) }
        manager.endPhoneSession("viewer") // settings or lost focus is not PiP
        assertEquals("phone",manager.leaseStatus()?.owner)
        assertFalse(waiter.isCompleted)
        manager.previewVisibility(true)
        withTimeout(1000) { waiter.await() }
        val returned = checkNotNull(manager.leaseStatus())
        assertEquals("agent",returned.owner); assertNotEquals(lease.token,returned.token)
        assertEquals("STALE_OBSERVATION",runCatching { manager.operate("agent",returned.token,old,BackendOperation.Tap(1,1)) }.exceptionOrNull()?.message)
        assertEquals(0,root.inputs)
        assertTrue(manager.observe("agent",returned.token).isSuccess)
        assertTrue(manager.close("agent",returned.token,session).values["closed"] == true)
        assertEquals(1,root.closed)
    }
    @Test fun endingDuringPhoneTakeoverNeverSchedulesDelayedClose() = runBlocking {
        val session = open(); manager.beginPhoneSession("viewer")
        assertEquals(false,manager.close("agent",lease.token,session).values["closed"])
        manager.disconnectClient("agent"); manager.previewVisibility(true); manager.endPhoneSession("viewer")
        assertNull(manager.leaseStatus()); assertEquals(session,manager.state.value.sessionId); assertEquals(0,root.closed)
    }
    @Test fun onlyMatchingSessionAndCreatorCanFinishAndGestureMustDrain() = runBlocking {
        val session = open()
        assertEquals(false,manager.close("other",lease.token,session).values["closed"])
        assertEquals(false,manager.close("agent",lease.token,"old").values["closed"])
        manager.beginPhoneSession("viewer"); val gesture = manager.beginPhoneGesture()
        manager.previewVisibility(true); manager.endPhoneSession("viewer")
        assertEquals("phone",manager.leaseStatus()?.owner)
        manager.finishPhoneControl(gesture.token); assertEquals("agent",manager.leaseStatus()?.owner)
        manager.closeFromPhone(session); assertEquals("none",manager.handoffState("agent")); assertNull(manager.state.value.displayId)
    }
    @Test fun mcpRoundTripExposesOnlyTheCallersStatus() = runBlocking {
        val api = McpToolRegistry(manager)
        suspend fun call(tool: String, args: JSONObject = JSONObject(), owner: String = "agent") =
            api.call(tool,args.put("purpose","test"),owner).getJSONObject("structuredContent")
        assertTrue(call("get_status").getBoolean("pip_handoff_v1"))
        val sid = call("create_screen",JSONObject().put("lease_token",lease.token).put("pip_handoff",true)).getString("session_id")
        manager.previewVisibility(true)
        assertEquals("none",call("get_status",owner="other").getString("handoff_state"))
        assertEquals("remote",call("get_status").getString("handoff_state"))
        manager.beginPhoneSession("viewer")
        assertEquals("phone",call("get_status").getString("handoff_state"))
        manager.previewVisibility(true); manager.endPhoneSession("viewer")
        val status = call("get_status",JSONObject().put("wait_phone_session",sid))
        val renewed = call("acquire_control")
        assertEquals(status.getLong("control_generation"),renewed.getLong("generation"))
        assertTrue(call("close_screen",JSONObject().put("lease_token",renewed.getString("lease_token")).put("finish_session",sid)).getBoolean("closed"))
    }

    @Test fun dismissalWorksInEitherOrderButNotForExpansionOrStopAlone() {
        val pip = io.github.lejw0925.virtualscreen.ui.PipDismissal()
        pip.entered("expand"); assertNull(pip.exited()); pip.reset()
        assertNull(pip.stopped(false)); assertNull(pip.finished())
        pip.entered("locked"); assertNull(pip.stopped(true)); pip.reset()
        assertNull(pip.exited())
        pip.entered("stop-first"); assertNull(pip.stopped(true)); assertEquals("stop-first", pip.exited())
        assertNull(pip.finished())
        pip.entered("exit-first"); assertNull(pip.exited()); assertEquals("exit-first", pip.stopped(false))
        pip.entered("finished"); assertEquals("finished", pip.finished()); assertNull(pip.finished())
    }
    @Test fun pipCloseActionIsImmutableAndScopedToDisplaySession() {
        val context: Application = RuntimeEnvironment.getApplication()
        val first = io.github.lejw0925.virtualscreen.ui.closePipAction(context, "first").actionIntent
        val second = io.github.lejw0925.virtualscreen.ui.closePipAction(context, "second").actionIntent
        assertTrue(first.isImmutable); assertNotEquals(first,second)
        val intent = org.robolectric.Shadows.shadowOf(first).savedIntent
        assertEquals(VirtualScreenForegroundService.ACTION_CLOSE_DISPLAY,intent.action)
        assertEquals("first",intent.getStringExtra(RuntimeNotification.EXTRA_SESSION))
    }
    @Test fun releaseKeepsDisplayAndManualDismissClosesExactlyOnceAfterDetach() = runBlocking {
        val session = open()
        manager.releaseLease("agent",lease.token); manager.disconnectClient("agent")
        assertTrue(manager.retainsPreview()); assertEquals(PreviewStatus.VISIBLE,manager.state.value.previewStatus)
        assertNull(manager.leaseStatus()); assertEquals(0,root.closed)
        assertFalse(manager.requestPhoneClose("old")); assertNull(manager.leaseStatus())
        assertTrue(manager.requestPhoneClose(session)); assertFalse(manager.requestPhoneClose(session))
        manager.closeFromPhone(session); manager.closeFromPhone(session)
        assertNull(manager.state.value.displayId); assertFalse(manager.retainsPreview()); assertEquals(1,root.closed)
        val next = (manager.acquireLease("next") as LeaseDecision.Granted).lease
        assertTrue(manager.create(next.owner,next.token,pipHandoff=true).ok)
        assertFalse(manager.requestPhoneClose(session)); manager.closeFromPhone(session)
        assertEquals("next",manager.leaseStatus()?.owner); assertNotNull(manager.state.value.displayId)
    }
    @Test fun retainedPipRequiresFreshLeaseAndMatchingVisibleSessionAndNeverRecreates() = runBlocking {
        val session = open(); manager.disconnectClient("agent")
        val next = (manager.acquireLease("next") as LeaseDecision.Granted).lease
        assertFalse(manager.resumePreview("agent",lease.token,session).ok)
        assertFalse(manager.resumePreview("next",next.token,"stale").ok)
        manager.previewVisibility(false); assertFalse(manager.resumePreview("next",next.token,session).ok)
        manager.previewVisibility(true)
        val api = McpToolRegistry(manager)
        suspend fun resume() = api.call("create_screen",JSONObject().put("purpose","resume")
            .put("lease_token",next.token).put("pip_handoff",true).put("resume_session",session),"next")
            .getJSONObject("structuredContent")
        assertTrue(resume().getBoolean("resumed")); assertEquals("remote",manager.handoffState("next"))
        assertEquals(0,root.closed); manager.beginPhoneSession("user")
        assertFalse(resume().getBoolean("ok")); assertEquals("phone",manager.leaseStatus()?.owner)
        manager.closeFromPhone(session); assertFalse(resume().getBoolean("ok")); assertNull(manager.state.value.displayId)
    }
}
