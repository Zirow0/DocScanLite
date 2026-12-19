package com.docscanlite.core.utils

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

actual object PlatformTime {
    actual fun nowMillis(): Long = System.currentTimeMillis()
    actual fun formatDateTime(timestampMillis: Long): String =
        SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(timestampMillis))
}
