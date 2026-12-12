package dev.infusion.core.domain.catalog

import dev.infusion.core.domain.candidate.SourceEntryFingerprint
import dev.infusion.core.model.PlayableCandidate
import dev.infusion.core.model.SourceEntryEvidence
import dev.infusion.core.model.TitleId

data class LastPlayedSource(
    val sourceId: String,
    val canonicalTitleId: String,
    val nativeItemId: String,
    val familyId: String,
    val candidateId: String?,
    val providerName: String,
    val originalLabel: String,
    val providerDescription: String?,
    val resolution: String?,
    val sizeBytes: Long?,

    val entryEvidence: SourceEntryEvidence? = null,
) {
    companion object {

        const val MAX_PROVIDER_NAME = 80

        const val MAX_ORIGINAL_LABEL = 200

        const val MAX_PROVIDER_DESCRIPTION = 400

        const val MAX_NATIVE_ITEM_ID = 512

        const val MAX_RESOLUTION = 16

        const val MAX_DISPLAY_CHARACTERS =
            MAX_PROVIDER_NAME + MAX_ORIGINAL_LABEL + MAX_PROVIDER_DESCRIPTION +
                MAX_NATIVE_ITEM_ID + MAX_RESOLUTION

        const val MAX_EVIDENCE_CHARACTERS = SourceEntryFingerprint.MAX_ENCODED_CHARACTERS
    }
}

fun sourceAddressTitleId(unitKey: String): TitleId? =
    parseEpisodeUnitKey(unitKey)?.seriesTitleId
        ?: runCatching { TitleId.fromString(unitKey) }.getOrNull()

fun lastPlayedSourceOf(candidate: PlayableCandidate, unitKey: String): LastPlayedSource? {
    val canonicalTitleId = sourceAddressTitleId(unitKey)?.value?.toString() ?: return null

    val declaration = displayDeclarationOf(candidate)
    return LastPlayedSource(
        sourceId = candidate.sourceId.value.toString(),
        canonicalTitleId = canonicalTitleId,
        nativeItemId = candidate.nativeItemId.nativeId.take(LastPlayedSource.MAX_NATIVE_ITEM_ID),
        familyId = candidate.familyId.digest,
        candidateId = candidate.candidateId.value.toString(),
        providerName = sanitizeDisplayText(candidate.providerName, LastPlayedSource.MAX_PROVIDER_NAME),
        originalLabel = declaration.name,
        providerDescription = declaration.description,
        resolution = candidate.facts.resolution
            ?.let { sanitizeDisplayText(it, LastPlayedSource.MAX_RESOLUTION) }
            ?.takeIf { it.isNotBlank() },
        sizeBytes = candidate.facts.sizeBytes,

        entryEvidence = candidate.identityEvidence,
    )
}

data class DisplayDeclaration(

    val name: String,

    val description: String?,
) {

    val isComparable: Boolean
        get() = name.isNotBlank() && !description.isNullOrBlank()
}

fun displayDeclarationOf(candidate: PlayableCandidate): DisplayDeclaration =
    DisplayDeclaration(
        name = sanitizeDisplayText(candidate.originalLabel, LastPlayedSource.MAX_ORIGINAL_LABEL),
        description = candidate.providerDescription
            ?.let { sanitizeDisplayText(it, LastPlayedSource.MAX_PROVIDER_DESCRIPTION) }
            ?.takeIf { it.isNotBlank() },
    )

fun sanitizeDisplayText(raw: String, maxLength: Int): String {
    if (raw.isEmpty() || maxLength <= 0) return ""
    var text = raw
    for (pattern in SECRET_SHAPED_PATTERNS) {
        text = pattern.replace(text, REDACTED)
    }
    text = text.replace(CONTROL_CHARACTERS, " ")
    text = MULTIPLE_SPACES.replace(text, " ")
    text = text.trim()
    if (text.length <= maxLength) return text

    var end = maxLength
    if (text[end - 1].isHighSurrogate()) end -= 1
    return text.substring(0, end)
}

fun isUrlOrSecretShapedIdentityText(raw: String): Boolean {
    if (URL_SHAPED_PATTERNS.any { it.containsMatchIn(raw) }) return true
    return OPAQUE_TOKEN_PATTERN.findAll(raw).any { match -> match.value.any { it !in HEX_CHARACTERS } }
}

private const val REDACTED = "…"

private val URL_SHAPED_PATTERNS = listOf(
    Regex("""[A-Za-z][A-Za-z0-9+.\-]*://\S+"""),
    Regex("""magnet:\?\S+""", RegexOption.IGNORE_CASE),
    Regex("""www\.\S+""", RegexOption.IGNORE_CASE),
)

private val OPAQUE_TOKEN_PATTERN =
    Regex("""(?=[A-Za-z0-9_\-+/=]*\d)(?=[A-Za-z0-9_\-+/=]*[A-Za-z])[A-Za-z0-9_\-+/=]{32,}""")

private val SECRET_SHAPED_PATTERNS = URL_SHAPED_PATTERNS + OPAQUE_TOKEN_PATTERN

private const val HEX_CHARACTERS = "0123456789abcdefABCDEF"

private val CONTROL_CHARACTERS = Regex("""[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F]""")
private val MULTIPLE_SPACES = Regex("""[ \t]{2,}""")

interface LastPlayedSourceStore {

    suspend fun record(profileId: String, unitKey: String, source: LastPlayedSource): Boolean

    suspend fun find(profileId: String, unitKey: String): LastPlayedSource?

    suspend fun clearForSource(sourceId: String): Int

    suspend fun clearForProfile(profileId: String): Int
}
