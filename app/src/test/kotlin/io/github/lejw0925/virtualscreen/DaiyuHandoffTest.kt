package io.github.lejw0925.virtualscreen

import android.app.Application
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
}
