package com.ridermesh.lab.transport

/** Bounded, deterministic startup recovery. No retries for denied permissions. */
internal object StartRecovery {
    const val RADIO_ERROR = 8007
    private val stale = setOf(8001, 8002, 8008, 8009)

    fun nextAttempt(currentAttempt: Int, code: Int?, timedOut: Boolean = false): Int? = when {
        currentAttempt == 0 && (code == RADIO_ERROR || (code != null && code in stale) || timedOut) -> 1
        currentAttempt == 1 && code == RADIO_ERROR -> 2
        else -> null
    }

    fun lowPower(attempt: Int): Boolean = attempt == 2

    fun guidance(code: Int?): String = when (code) {
        RADIO_ERROR -> "Radio error: enable Bluetooth and Wi-Fi manually; if enabled, toggle them off/on, close other Nearby apps and retry. For the first test turn airplane mode off. On Samsung, try with Location enabled. If the failure remains, update Google Play services or reboot."
        8001, 8002, 8008, 8009 -> "Nearby still has an active or out-of-order session. Reset, wait a few seconds, then retry."
        8003, 8005, 8011, 8012 -> "The peer link changed or failed. Reset both phones, rediscover the other phone, and verify the pairing code again."
        8004 -> "The other rider rejected the connection. Do not bypass code verification."
        8025 -> "Turn Location ON and retry."
        8032, 8033 -> "Missing Wi-Fi manifest permission. Reinstall the corrected RiderMesh APK."
        8026, 8027, 8028, 8029, 8030, 8031, 8034, 8035, 8036, 8037, 8038, 8039 -> "Required Nearby permission denied or missing. Check App permissions, grant Nearby devices, and retry."
        else -> "Check radio readiness, reset both phones, and share the diagnostic report if it repeats."
    }
}
