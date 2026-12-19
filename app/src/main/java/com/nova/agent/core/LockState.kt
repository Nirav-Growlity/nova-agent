package com.nova.agent.core

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager

/** Snapshot of whether the phone is locked and whether the screen is on. */
class LockState(context: Context) {
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)

    /** True when the user would have to unlock (PIN/pattern/biometric) to use the phone. */
    val isDeviceLocked: Boolean get() = keyguard.isDeviceLocked

    /** True when any keyguard (even swipe) is showing. */
    val isKeyguardShowing: Boolean get() = keyguard.isKeyguardLocked

    val isScreenOn: Boolean get() = power.isInteractive
}
