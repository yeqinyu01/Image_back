package com.example.image_back.domain

import java.text.Normalizer
import java.util.Locale

/**
 * Same identity rule as the backend's album-name.ts: NFC, upper-case, NFC,
 * lower-case, NFC. Upper-then-lower makes common fold equivalents such as
 * Greek final sigma agree. The original spelling remains the display name.
 */
fun albumIdentityKey(name: String): String {
    fun nfc(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFC)
    return nfc(nfc(name).uppercase(Locale.ROOT).let(::nfc).lowercase(Locale.ROOT))
}
