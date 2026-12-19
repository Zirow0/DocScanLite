package com.docscanlite.navigation

/**
 * Multiplatform URL-safe argument codec so Linux/Windows/Android file paths pass safely through Navigation routes
 */
object RouteArgCodec {
    private const val HEX = "0123456789ABCDEF"

    fun encode(raw: String): String {
        val bytes = raw.encodeToByteArray()
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            val isUnreserved = (v in 'a'.code..'z'.code) ||
                (v in 'A'.code..'Z'.code) ||
                (v in '0'.code..'9'.code) ||
                v == '-'.code || v == '_'.code || v == '.'.code
            if (isUnreserved) {
                sb.append(v.toChar())
            } else {
                sb.append('%')
                sb.append(HEX[v ushr 4])
                sb.append(HEX[v and 0x0F])
            }
        }
        return sb.toString()
    }

    fun decode(encoded: String): String {
        if (!encoded.contains('%')) return encoded
        val out = ByteArray(encoded.length)
        var outIdx = 0
        var i = 0
        while (i < encoded.length) {
            val c = encoded[i]
            if (c == '%' && i + 2 < encoded.length) {
                val hi = encoded[i + 1].digitToIntOrNull(16)
                val lo = encoded[i + 2].digitToIntOrNull(16)
                if (hi != null && lo != null) {
                    out[outIdx++] = ((hi shl 4) or lo).toByte()
                    i += 3
                    continue
                }
            }
            out[outIdx++] = c.code.toByte()
            i++
        }
        return out.decodeToString(0, outIdx)
    }
}

sealed class Destinations(val route: String) {
    data object Splash : Destinations("splash")
    data object Gallery : Destinations("gallery")
    data object Camera : Destinations("camera")
    data object BoundsEdit : Destinations("bounds_edit?imagePath={imagePath}") {
        fun createRoute(imagePath: String) = "bounds_edit?imagePath=${RouteArgCodec.encode(imagePath)}"
    }
    data object DocumentDetails : Destinations("document/{documentId}") {
        fun createRoute(documentId: String) = "document/${RouteArgCodec.encode(documentId)}"
    }
    data object EditDocument : Destinations("edit?documentId={documentId}&imagePath={imagePath}") {
        fun createRoute(documentId: String? = null, imagePath: String? = null): String {
            val params = mutableListOf<String>()
            documentId?.let { params.add("documentId=${RouteArgCodec.encode(it)}") }
            imagePath?.let { params.add("imagePath=${RouteArgCodec.encode(it)}") }
            return "edit?${params.joinToString("&")}"
        }

        fun createRouteFromCamera(imagePath: String) = "edit?imagePath=${RouteArgCodec.encode(imagePath)}"
        fun createRouteFromDocument(documentId: String) = "edit?documentId=${RouteArgCodec.encode(documentId)}"
    }
    data object OCR : Destinations("ocr/{documentId}") {
        fun createRoute(documentId: String) = "ocr/${RouteArgCodec.encode(documentId)}"
    }
    data object Export : Destinations("export/{documentId}") {
        fun createRoute(documentId: String) = "export/${RouteArgCodec.encode(documentId)}"
    }
    data object Settings : Destinations("settings")
}
