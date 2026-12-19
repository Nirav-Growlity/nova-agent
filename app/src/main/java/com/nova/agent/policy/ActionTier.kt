package com.nova.agent.policy

enum class ActionTier {
    /** Runs immediately: navigation, opening apps, music, timers, questions. */
    SAFE,

    /** Needs a confirmation naming exactly what happens (plus an unlocked phone in Phone mode). */
    SENSITIVE,

    /** Always refused: payments, checkout, OTP/password/PIN/card fields, payment and banking apps. */
    FORBIDDEN,
}
