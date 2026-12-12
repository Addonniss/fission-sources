package dev.infusion.feature.configweb

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

object AddonInstallIdentity {

    const val PREFIX: String = "sha256:"

    const val HEX_CHARS: Int = 24

    const val LENGTH: Int = PREFIX.length + HEX_CHARS

    private const val HEX = "0123456789abcdef"

    fun derive(manifestUrl: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(manifestUrl.toByteArray(StandardCharsets.UTF_8))
        val hex = StringBuilder(digest.size * 2)
        for (byte in digest) {
            val value = byte.toInt() and 0xff
            hex.append(HEX[value shr 4]).append(HEX[value and 0x0f])
        }
        return PREFIX + hex.substring(0, HEX_CHARS)
    }

    fun matches(candidate: String?, manifestUrl: String?): Boolean {
        if (candidate == null || manifestUrl == null) return false
        if (!looksDerived(candidate)) return false
        return candidate == derive(manifestUrl)
    }

    fun looksDerived(token: String): Boolean {
        if (token.length != LENGTH) return false
        if (!token.startsWith(PREFIX)) return false
        for (index in PREFIX.length until token.length) {
            if (HEX.indexOf(token[index]) < 0) return false
        }
        return true
    }
}
