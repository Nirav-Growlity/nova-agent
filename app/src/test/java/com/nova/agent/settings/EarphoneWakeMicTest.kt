package com.nova.agent.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EarphoneWakeMicTest {

    /** Holding the call link while idle turns earbud taps into call controls. */
    @Test
    fun bluetoothEarbudsAreLeftAloneByDefault() {
        assertEquals(EarphoneWakeMic.PHONE, NovaSettings().earphoneWakeMic)
        assertFalse(NovaSettings().earphoneWakeMic.usesHeadset(bluetooth = true))
    }

    @Test
    fun headsetMicIsUsedWhenChosen() = assertTrue(EarphoneWakeMic.HEADSET.usesHeadset(bluetooth = true))

    @Test
    fun wiredHeadsetsAlwaysUseTheirOwnMic() =
        EarphoneWakeMic.entries.forEach { assertTrue(it.usesHeadset(bluetooth = false)) }
}
