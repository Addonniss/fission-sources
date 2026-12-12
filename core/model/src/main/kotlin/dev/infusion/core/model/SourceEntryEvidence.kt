package dev.infusion.core.model

enum class SourceIdentityKind(val strength: SourceIdentityStrength) {
    VIDEO_HASH(SourceIdentityStrength.STRONG_ENTRY),
    TORRENT(SourceIdentityStrength.STRONG_ENTRY),
    GROUPING(SourceIdentityStrength.GROUPING),
    RELEASE_NAME(SourceIdentityStrength.SUPPLEMENTARY),
}

enum class SourceIdentityStrength {

    STRONG_ENTRY,

    GROUPING,

    SUPPLEMENTARY,
}

data class EntryToken(
    val kind: SourceIdentityKind,

    val fingerprint: String,
) {
    init {
        require(fingerprint.length == FINGERPRINT_HEX_LENGTH) {
            "fingerprint must be $FINGERPRINT_HEX_LENGTH hex characters"
        }
        require(fingerprint.all { it in '0'..'9' || it in 'a'..'f' }) {
            "fingerprint must be lowercase hex"
        }
    }

    companion object {
        const val FINGERPRINT_HEX_LENGTH = 64
    }
}

data class SourceEntryEvidence(

    val version: Int = CURRENT_VERSION,

    val strong: EntryToken? = null,

    val grouping: EntryToken? = null,

    val release: EntryToken? = null,

    val releaseStem: EntryToken? = null,
) {

    fun isEmpty(): Boolean = strong == null && grouping == null && release == null && releaseStem == null

    companion object {
        const val CURRENT_VERSION = 1
    }
}
