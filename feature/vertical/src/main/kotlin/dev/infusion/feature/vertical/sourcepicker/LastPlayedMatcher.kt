package dev.infusion.feature.vertical.sourcepicker

import dev.infusion.core.domain.candidate.SourceEntryFingerprint
import dev.infusion.core.domain.catalog.LastPlayedSource
import dev.infusion.core.domain.catalog.displayDeclarationOf
import dev.infusion.core.model.EntryToken
import dev.infusion.core.model.PlayableCandidate
import dev.infusion.core.model.SourceEntryEvidence
import dev.infusion.core.model.SourceIdentityKind
import dev.infusion.core.model.SourceIdentityStrength
import dev.infusion.feature.vertical.model.LastPlayedTabState
import dev.infusion.feature.vertical.model.PickerRow
import dev.infusion.feature.vertical.model.PickerRowState

object LastPlayedMatcher {

    const val ROW_KEY = "last-played:source"

    const val NOTE_RESOLVING = "Resolving previous source…"

    const val NOTE_PROVIDER_FAILED = "Previous source's provider failed"

    const val NOTE_NO_LONGER_AVAILABLE = "Previously played source no longer available"

    const val NOTE_AMBIGUOUS = "Previous source could not be identified reliably"

    fun resolve(
        record: LastPlayedSource,
        sourceRows: List<PickerRow>,
        providerStatus: String?,
        resolutionComplete: Boolean,
    ): LastPlayedTabState {

        val comparable = sourceRows
            .mapNotNull { row -> candidateOf(row)?.let { row to it } }
            .filter { (_, candidate) -> reproducesItem(record, candidate) }
        val evidence = record.entryEvidence?.takeUnless { it.isEmpty() }
        val primary = if (evidence == null) {
            resolveLegacy(record, comparable, providerStatus, resolutionComplete)
        } else {
            resolveWithEvidence(record, evidence, comparable, providerStatus, resolutionComplete)
        }

        if (primary is LastPlayedTabState.Matched) return primary
        return resolveByDeclaration(record, comparable)
            ?: resolveByReleaseStem(record, comparable)
            ?: primary
    }

    private fun resolveByReleaseStem(
        record: LastPlayedSource,
        comparable: List<Pair<PickerRow, PlayableCandidate>>,
    ): LastPlayedTabState? {
        val evidence = record.entryEvidence?.takeUnless { it.isEmpty() } ?: return null
        val recorded = evidence.release ?: return null
        val recordedStem = evidence.releaseStem
        val tied = comparable.filter { (_, candidate) ->
            reproducesFamily(record, candidate) &&
                !contradictsStrongEvidence(record, candidate) &&
                sharesReleaseStem(recorded, recordedStem, candidate.identityEvidence)
        }
        if (tied.size != 1) return null
        return matched(record, tied.single())
    }

    private fun sharesReleaseStem(
        recorded: EntryToken,
        recordedStem: EntryToken?,
        candidate: SourceEntryEvidence?,
    ): Boolean {
        val declared = candidate?.release ?: return false
        val declaredStem = candidate.releaseStem
        if (declared.fingerprint == recorded.fingerprint) return true
        if (declaredStem != null && declaredStem.fingerprint == recorded.fingerprint) return true
        if (recordedStem != null) {
            if (recordedStem.fingerprint == declared.fingerprint) return true
            if (declaredStem != null && recordedStem.fingerprint == declaredStem.fingerprint) return true
        }
        return false
    }

    private fun resolveByDeclaration(
        record: LastPlayedSource,
        comparable: List<Pair<PickerRow, PlayableCandidate>>,
    ): LastPlayedTabState? {
        val recordName = record.originalLabel
        val recordDescription = record.providerDescription

        if (recordName.isBlank() || recordDescription.isNullOrBlank()) return null

        var tied = comparable.filter { (_, candidate) ->
            val declaration = displayDeclarationOf(candidate)
            declaration.isComparable &&
                declaration.name == recordName &&
                declaration.description == recordDescription &&
                !contradictsStrongEvidence(record, candidate)
        }

        if (tied.isEmpty()) return null

        for (slot in listOfNotNull(record.entryEvidence?.grouping, record.entryEvidence?.release)) {
            val refined = tied.filter { (_, candidate) ->
                SourceEntryFingerprint.slotOf(candidate.identityEvidence, slot.kind) == slot.fingerprint
            }
            if (refined.isNotEmpty()) tied = refined
        }
        val recordSize = record.sizeBytes
        if (recordSize != null) {
            val refined = tied.filter { (_, candidate) -> candidate.facts.sizeBytes == recordSize }
            if (refined.isNotEmpty()) tied = refined
        }
        if (tied.size == 1) return matched(record, tied.single())

        val eligible = tied.firstOrNull { (row, _) -> SourceCandidateProjection.isEligible(row) }
        return matched(record, eligible ?: tied.first())
    }

    private fun contradictsStrongEvidence(
        record: LastPlayedSource,
        candidate: PlayableCandidate,
    ): Boolean {
        val recordedStrong = record.entryEvidence?.strong ?: return false
        val currentStrong = candidate.identityEvidence?.strong ?: return false
        return recordedStrong.fingerprint != currentStrong.fingerprint
    }

    fun declarationInputsOf(sourceRows: List<PickerRow>): List<List<String?>> =
        sourceRows.map { row ->
            val candidate = candidateOf(row)
            listOf(
                candidate?.originalLabel ?: "",
                candidate?.providerDescription,

                SourceEntryFingerprint.slotOf(candidate?.identityEvidence, SourceIdentityKind.RELEASE_NAME),
                candidate?.identityEvidence?.releaseStem?.fingerprint,
            )
        }

    private fun resolveLegacy(
        record: LastPlayedSource,
        comparable: List<Pair<PickerRow, PlayableCandidate>>,
        providerStatus: String?,
        resolutionComplete: Boolean,
    ): LastPlayedTabState {
        val exact = comparable.filter { (_, candidate) -> reproducesFamily(record, candidate) }
        if (exact.size == 1) return matched(record, exact.first())
        if (exact.size > 1) {

            val recordSize = record.sizeBytes
            if (recordSize != null) {
                val bySize = exact.filter { (_, candidate) -> candidate.facts.sizeBytes == recordSize }
                if (bySize.size == 1) return matched(record, bySize.first())
            }
            return LastPlayedTabState.Ambiguous(record = record, candidateCount = exact.size)
        }
        return absentOrUnresolved(record, providerStatus, resolutionComplete)
    }

    private fun resolveWithEvidence(
        record: LastPlayedSource,
        evidence: SourceEntryEvidence,
        comparable: List<Pair<PickerRow, PlayableCandidate>>,
        providerStatus: String?,
        resolutionComplete: Boolean,
    ): LastPlayedTabState {

        val slots = listOfNotNull(evidence.strong, evidence.grouping, evidence.release)
            .sortedBy { it.kind.strength.ordinal }
        val strongest = slots.first()
        val strongKind = strongest.kind.strength == SourceIdentityStrength.STRONG_ENTRY

        val rowsOfKind = comparable.filter { (_, candidate) ->
            SourceEntryFingerprint.slotOf(candidate.identityEvidence, strongest.kind) != null &&
                (strongKind || reproducesFamily(record, candidate))
        }

        if (rowsOfKind.isEmpty()) {
            if (comparable.isEmpty()) {
                return absentOrUnresolved(record, providerStatus, resolutionComplete)
            }
            return LastPlayedTabState.Ambiguous(record = record, candidateCount = comparable.size)
        }

        var matches = rowsOfKind.filter { (_, candidate) ->
            SourceEntryFingerprint.slotOf(candidate.identityEvidence, strongest.kind) == strongest.fingerprint
        }
        if (matches.size == 1) return matched(record, matches.single())
        if (matches.isEmpty()) {
            if (!strongKind) {

                return LastPlayedTabState.Ambiguous(record = record, candidateCount = comparable.size)
            }

            return absentOrUnresolved(record, providerStatus, resolutionComplete)
        }

        for (weaker in slots.drop(1)) {
            val tied = matches.filter { (_, candidate) ->
                SourceEntryFingerprint.slotOf(candidate.identityEvidence, weaker.kind) != null
            }

            if (tied.isEmpty()) continue
            matches = tied.filter { (_, candidate) ->
                SourceEntryFingerprint.slotOf(candidate.identityEvidence, weaker.kind) == weaker.fingerprint
            }

            if (matches.isEmpty()) {
                return LastPlayedTabState.Ambiguous(record = record, candidateCount = tied.size)
            }
            if (matches.size == 1) return matched(record, matches.single())
        }

        return LastPlayedTabState.Ambiguous(record = record, candidateCount = matches.size)
    }

    private fun matched(
        record: LastPlayedSource,
        pair: Pair<PickerRow, PlayableCandidate>,
    ): LastPlayedTabState {
        val (row, candidate) = pair
        return LastPlayedTabState.Matched(
            record = record,
            candidate = candidate,
            state = row.state,
            providerInstanceLabel = row.providerInstanceLabel,
        )
    }

    private fun absentOrUnresolved(
        record: LastPlayedSource,
        providerStatus: String?,
        resolutionComplete: Boolean,
    ): LastPlayedTabState = when {
        providerStatus?.startsWith("failed") == true -> LastPlayedTabState.ProviderFailed(record)
        providerStatus == "pending" -> LastPlayedTabState.Resolving(record)

        resolutionComplete -> LastPlayedTabState.NoLongerAvailable(record)
        providerStatus?.startsWith("resolved") == true -> LastPlayedTabState.NoLongerAvailable(record)

        else -> LastPlayedTabState.Resolving(record)
    }

    fun row(state: LastPlayedTabState, fallbackInstanceLabel: String? = null): PickerRow? {
        val record = when (state) {
            LastPlayedTabState.Absent -> return null
            is LastPlayedTabState.Resolving -> state.record
            is LastPlayedTabState.Matched -> state.record
            is LastPlayedTabState.ProviderFailed -> state.record
            is LastPlayedTabState.NoLongerAvailable -> state.record
            is LastPlayedTabState.Ambiguous -> state.record
        }
        val instanceLabel = when (state) {
            is LastPlayedTabState.Matched -> state.providerInstanceLabel ?: record.providerName
            else -> fallbackInstanceLabel ?: record.providerName
        }
        val rowState = when (state) {
            is LastPlayedTabState.Matched -> state.state
            is LastPlayedTabState.Resolving ->
                unavailable(NOTE_RESOLVING, record)
            is LastPlayedTabState.ProviderFailed ->
                unavailable(NOTE_PROVIDER_FAILED, record)
            is LastPlayedTabState.NoLongerAvailable ->
                unavailable(NOTE_NO_LONGER_AVAILABLE, record)
            is LastPlayedTabState.Ambiguous ->
                unavailable(NOTE_AMBIGUOUS, record)
            LastPlayedTabState.Absent -> return null
        }
        return PickerRow(
            key = ROW_KEY,
            state = rowState,
            providerKey = record.sourceId,
            providerLabel = record.providerName,
            providerInstanceLabel = instanceLabel,
            sizeBytes = record.sizeBytes,
        )
    }

    private fun unavailable(note: String, record: LastPlayedSource): PickerRowState.Unavailable =
        PickerRowState.Unavailable(
            note = note,
            fileLabel = record.originalLabel,
            description = record.providerDescription,
        )

    private fun reproducesItem(record: LastPlayedSource, candidate: PlayableCandidate): Boolean =
        candidate.sourceId.value.toString() == record.sourceId &&
            candidate.nativeItemId.nativeId == record.nativeItemId

    private fun reproducesFamily(record: LastPlayedSource, candidate: PlayableCandidate): Boolean =
        candidate.familyId.digest == record.familyId

    private fun candidateOf(row: PickerRow): PlayableCandidate? = when (val state = row.state) {
        is PickerRowState.Ready -> state.candidate
        is PickerRowState.Expired -> state.candidate
        is PickerRowState.Unsupported -> state.candidate
        is PickerRowState.Unauthorized -> state.candidate
        is PickerRowState.TimedOut -> state.candidate
        is PickerRowState.Failed -> state.candidate
        is PickerRowState.ExternalLink -> state.candidate
        is PickerRowState.Unavailable -> null
        PickerRowState.Loading -> null
    }
}
