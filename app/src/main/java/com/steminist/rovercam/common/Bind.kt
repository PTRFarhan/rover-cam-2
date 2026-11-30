package com.steminist.rovercam.common

/**
 * Binding phrase seperti ExpressLRS: kamera dan viewer harus memakai phrase yang sama.
 * Phrase diubah menjadi ID 16 hex (FNV-1a 64 bit). Rumus yang sama ada di web/app.js.
 */
object Bind {
    fun id(phrase: String): String {
        if (phrase.isBlank()) return ""
        var h = 0xcbf29ce484222325UL
        for (b in ("rovercam:" + phrase.trim()).toByteArray(Charsets.UTF_8)) {
            h = h xor b.toUByte().toULong()
            h *= 0x100000001b3UL
        }
        return h.toString(16).padStart(16, '0')
    }
}
