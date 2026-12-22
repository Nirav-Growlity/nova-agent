package com.nova.agent.service

import com.nova.agent.core.EventLog
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The service is on only during a task, with Android's settings and service connection faked. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AccessibilitySwitchTest {
    private val nova = "com.nova.agent/com.nova.agent.service.NovaAccessibilityService"
    private val talkBack = "com.google.android.marvin.talkback/.TalkBackService"
    private val instance = MutableStateFlow<String?>(null)

    private inner class FakePort(override var canSwitch: Boolean, initial: String = "") : AccessibilityPort {
        var connects = true
        var refuseWrites = false
        var ignoreWrites = false
        var selfDisabled = 0

        init { if (EnabledServices.contains(initial, nova)) instance.value = "service" }

        override var enabledServices: String = initial
            set(value) {
                if (refuseWrites) throw SecurityException("no grant")
                if (ignoreWrites) return
                field = value
                instance.value = if (connects && EnabledServices.contains(value, nova)) "service" else null
            }

        override fun disableSelf() {
            selfDisabled++
            instance.value = null
        }
    }

    private fun switch(port: AccessibilityPort) = AccessibilitySwitch(port, nova, instance, EventLog())

    @Test fun `on for the task, off after it, other services untouched`() = runTest {
        val port = FakePort(canSwitch = true, initial = talkBack)
        val result = switch(port).withService { service ->
            assertEquals("service", service)
            assertEquals("$talkBack:$nova", port.enabledServices)
            "done"
        }
        assertEquals("done", result)
        assertEquals(talkBack, port.enabledServices)
        assertNull(instance.value)
    }

    @Test fun `off after a task that throws`() = runTest {
        val port = FakePort(canSwitch = true)
        runCatching { switch(port).withService { error("boom") } }
        assertEquals("", port.enabledServices)
    }

    @Test fun `off after a cancelled task`() = runTest {
        val port = FakePort(canSwitch = true)
        val job = launch { switch(port).withService { awaitCancellation() } }
        runCurrent()
        assertTrue(EnabledServices.contains(port.enabledServices, nova))
        job.cancelAndJoin()
        assertEquals("", port.enabledServices)
    }

    @Test fun `without the grant the user's own setting stays`() = runTest {
        val on = FakePort(canSwitch = false, initial = nova)
        switch(on).withService { assertEquals("service", it) }
        switch(on).turnOffIfIdle()
        assertEquals(nova, on.enabledServices)

        instance.value = null
        val off = FakePort(canSwitch = false)
        switch(off).withService { assertNull(it) }
        assertEquals("", off.enabledServices)
    }

    @Test fun `a service that never connects gives null and is turned off again`() = runTest {
        val port = FakePort(canSwitch = true).apply { connects = false }
        switch(port).withService { assertNull(it) }
        assertEquals("", port.enabledServices)
    }

    @Test fun `left on after a crash is turned off, but never during a task`() = runTest {
        val port = FakePort(canSwitch = true, initial = nova)
        val switch = switch(port)
        val job = launch { switch.withService { awaitCancellation() } }
        runCurrent()
        switch.turnOffIfIdle()
        assertTrue(switch.isEnabled)
        job.cancelAndJoin()

        port.enabledServices = nova
        switch.turnOffIfIdle()
        assertFalse(switch.isEnabled)
    }

    @Test fun `falls back to disableSelf when the setting can't be written`() = runTest {
        val port = FakePort(canSwitch = true, initial = nova).apply { refuseWrites = true }
        switch(port).turnOffIfIdle()
        assertEquals(1, port.selfDisabled)
    }

    @Test fun `falls back to disableSelf when the phone ignores the write`() = runTest {
        val port = FakePort(canSwitch = true, initial = nova).apply { ignoreWrites = true }
        switch(port).turnOffIfIdle()
        assertEquals(1, port.selfDisabled)
    }

    @Test fun `off after the task even if the grant was taken away during it`() = runTest {
        val port = FakePort(canSwitch = true)
        switch(port).withService {
            port.canSwitch = false
            port.refuseWrites = true
        }
        assertEquals(1, port.selfDisabled)
        assertNull(instance.value)
    }

    @Test fun `a second task waits for the first and gets its own service`() = runTest {
        val port = FakePort(canSwitch = true)
        val switch = switch(port)
        val order = mutableListOf<String>()
        val first = launch { switch.withService { order += "first"; awaitCancellation() } }
        val second = launch { switch.withService { order += "second $it" } }
        runCurrent()
        assertEquals(listOf("first"), order)
        first.cancelAndJoin()
        second.join()
        assertEquals(listOf("first", "second service"), order)
        assertEquals("", port.enabledServices)
    }

    @Test fun `short and full names are the same service`() {
        val short = "com.nova.agent/.service.NovaAccessibilityService"
        assertTrue(EnabledServices.contains(short, nova))
        assertEquals(short, EnabledServices.add(short, nova))
        assertEquals(talkBack, EnabledServices.remove("$short:$talkBack", nova))
    }
}
