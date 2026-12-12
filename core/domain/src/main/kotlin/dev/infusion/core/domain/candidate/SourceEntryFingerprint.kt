package dev.infusion.core.domain.candidate

import dev.infusion.core.domain.catalog.isUrlOrSecretShapedIdentityText
import dev.infusion.core.model.EntryToken
import dev.infusion.core.model.SourceEntryEvidence
import dev.infusion.core.model.SourceIdentityKind
import java.security.MessageDigest

object SourceEntryFingerprint {

    private const val DOMAIN = "infusion/source-entry/v1"

    const val VERSION_PREFIX = "v1"

    const val MAX_VIDEO_HASH_CHARACTERS = 64
    const val MIN_VIDEO_HASH_CHARACTERS = 8

    const val INFO_HASH_CHARACTERS = 40

    const val MAX_IDENTITY_TEXT_BYTES = 512

    const val MAX_ENCODED_CHARACTERS = 2 + 78 + 67 + 67 + 68

    private val CONTAINER_EXTENSIONS = setOf("mkv", "mp4", "ts", "webm", "avi", "mov", "m4v")

    const val MAX_FILE_INDEX = 9_999_999L

    fun of(
        videoHash: String? = null,
        bingeGroup: String? = null,
        filename: String? = null,
    ): SourceEntryEvidence? {
        val strong = videoHash
            ?.lowercase()
            ?.takeIf(::videoHashIsValid)
            ?.let { token(SourceIdentityKind.VIDEO_HASH, c1 = it, c2 = "") }
        val grouping = identityText(bingeGroup)?.let { token(SourceIdentityKind.GROUPING, c1 = it, c2 = "") }
        val release = identityText(filename)?.let { token(SourceIdentityKind.RELEASE_NAME, c1 = it, c2 = "") }

        val releaseStem = identityText(filename)
            ?.let(::containerStemOf)
            ?.let { token(SourceIdentityKind.RELEASE_NAME, c1 = it, c2 = "") }
        if (strong == null && grouping == null && release == null && releaseStem == null) return null
        return SourceEntryEvidence(
            version = SourceEntryEvidence.CURRENT_VERSION,
            strong = strong,
            grouping = grouping,
            release = release,
            releaseStem = releaseStem,
        )
    }

    fun containerStemOf(filename: String): String {
        val dot = filename.lastIndexOf('.')
        if (dot <= 0) return filename
        val extension = filename.substring(dot + 1).lowercase()
        if (extension !in CONTAINER_EXTENSIONS) return filename
        return filename.substring(0, dot)
    }

    fun slotOf(evidence: SourceEntryEvidence?, kind: SourceIdentityKind): String? =
        when (kind) {
            SourceIdentityKind.VIDEO_HASH, SourceIdentityKind.TORRENT ->
                evidence?.strong?.takeIf { it.kind == kind }?.fingerprint

            SourceIdentityKind.GROUPING -> evidence?.grouping?.fingerprint
            SourceIdentityKind.RELEASE_NAME -> evidence?.release?.fingerprint
        }

    fun encode(evidence: SourceEntryEvidence?): String? {
        if (evidence == null || evidence.isEmpty()) return null
        val out = StringBuilder(MAX_ENCODED_CHARACTERS)
        out.append(VERSION_PREFIX)
        evidence.strong?.let { out.append("|s=").append(it.kind.name).append(':').append(it.fingerprint) }
        evidence.grouping?.let { out.append("|g=").append(it.fingerprint) }
        evidence.release?.let { out.append("|r=").append(it.fingerprint) }
        evidence.releaseStem?.let { out.append("|rs=").append(it.fingerprint) }
        val encoded = out.toString()

        if (encoded.length > MAX_ENCODED_CHARACTERS) return null
        return encoded
    }

    fun decode(raw: String?): SourceEntryEvidence? {
        if (raw.isNullOrEmpty() || raw.length > MAX_ENCODED_CHARACTERS) return null
        if (!raw.startsWith(VERSION_PREFIX)) return null
        var strong: EntryToken? = null
        var grouping: EntryToken? = null
        var release: EntryToken? = null
        var releaseStem: EntryToken? = null
        for (segment in raw.split('|').drop(1)) {
            when {
                segment.startsWith(STRONG_SLOT_PREFIX) -> {
                    if (strong != null || grouping != null || release != null || releaseStem != null) return null
                    strong = decodeStrong(segment.removePrefix(STRONG_SLOT_PREFIX)) ?: return null
                }

                segment.startsWith(STEM_RELEASE_SLOT_PREFIX) -> {
                    if (releaseStem != null) return null
                    val hex = hex64(segment.removePrefix(STEM_RELEASE_SLOT_PREFIX)) ?: return null
                    releaseStem = EntryToken(SourceIdentityKind.RELEASE_NAME, hex)
                }

                segment.startsWith(GROUPING_SLOT_PREFIX) -> {
                    if (grouping != null || release != null || releaseStem != null) return null
                    val hex = hex64(segment.removePrefix(GROUPING_SLOT_PREFIX)) ?: return null
                    grouping = EntryToken(SourceIdentityKind.GROUPING, hex)
                }

                segment.startsWith(RELEASE_SLOT_PREFIX) -> {
                    if (release != null || releaseStem != null) return null
                    val hex = hex64(segment.removePrefix(RELEASE_SLOT_PREFIX)) ?: return null
                    release = EntryToken(SourceIdentityKind.RELEASE_NAME, hex)
                }

                else -> return null
            }
        }
        val evidence = SourceEntryEvidence(
            version = SourceEntryEvidence.CURRENT_VERSION,
            strong = strong,
            grouping = grouping,
            release = release,
            releaseStem = releaseStem,
        )
        if (evidence.isEmpty()) return null

        if (encode(evidence) != raw) return null
        return evidence
    }

    private fun videoHashIsValid(value: String): Boolean =
        value.length in MIN_VIDEO_HASH_CHARACTERS..MAX_VIDEO_HASH_CHARACTERS &&
            value.all { it in '0'..'9' || it in 'a'..'f' }

    private fun identityText(raw: String?): String? {
        if (raw.isNullOrEmpty()) return null
        if (raw.toByteArray(Charsets.UTF_8).size > MAX_IDENTITY_TEXT_BYTES) return null
        if (raw.any { it.isISOControl() }) return null
        if (isUrlOrSecretShapedIdentityText(raw)) return null
        return raw
    }

    private fun token(kind: SourceIdentityKind, c1: String, c2: String): EntryToken =
        EntryToken(kind, sha256Hex(DOMAIN, kind.name, c1, c2))

    private fun sha256Hex(domain: String, kind: String, c1: String, c2: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(domain.toByteArray(Charsets.UTF_8))
        digest.update(0)
        digest.update(kind.toByteArray(Charsets.UTF_8))
        digest.update(0)
        digest.update(c1.toByteArray(Charsets.UTF_8))
        digest.update(0)
        digest.update(c2.toByteArray(Charsets.UTF_8))
        return digest.digest().toLowercaseHex()
    }

    private fun ByteArray.toLowercaseHex(): String {
        val hex = CharArray(size * 2)
        for (index in indices) {
            val value = this[index].toInt() and 0xFF
            hex[index * 2] = HEX_DIGITS[value ushr 4]
            hex[index * 2 + 1] = HEX_DIGITS[value and 0x0F]
        }
        return String(hex)
    }

    private const val STRONG_SLOT_PREFIX = "s="
    private const val GROUPING_SLOT_PREFIX = "g="
    private const val RELEASE_SLOT_PREFIX = "r="

    private const val STEM_RELEASE_SLOT_PREFIX = "rs="
    private const val HEX_DIGITS = "0123456789abcdef"

    private fun decodeStrong(payload: String): EntryToken? {
        val separator = payload.indexOf(':')
        if (separator <= 0) return null
        val kindName = payload.substring(0, separator)
        val kind = when (kindName) {
            SourceIdentityKind.VIDEO_HASH.name -> SourceIdentityKind.VIDEO_HASH
            SourceIdentityKind.TORRENT.name -> SourceIdentityKind.TORRENT
            else -> return null
        }
        val hex = hex64(payload.substring(separator + 1)) ?: return null
        return EntryToken(kind, hex)
    }

    private fun hex64(value: String): String? {
        if (value.length != EntryToken.FINGERPRINT_HEX_LENGTH) return null
        if (!value.all { it in '0'..'9' || it in 'a'..'f' }) return null
        return value
    }
}
