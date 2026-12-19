package com.docscanlite.core.utils

import kotlin.math.abs
import kotlin.math.roundToInt

expect object PlatformTime {
    fun nowMillis(): Long
    fun formatDateTime(timestampMillis: Long): String
}

fun formatTwoDecimals(value: Float): String {
    val scaled = (value * 100f).roundToInt()
    val sign = if (scaled < 0) "-" else ""
    val absVal = abs(scaled)
    val intPart = absVal / 100
    val fracPart = (absVal % 100).toString().padStart(2, '0')
    return "$sign$intPart.$fracPart"
}
