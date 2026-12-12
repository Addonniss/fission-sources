package dev.infusion.feature.vertical.sourcepicker

import dev.infusion.core.domain.catalog.LastPlayedSource
import dev.infusion.core.playback.api.SourceAutoplayPolicy
import dev.infusion.feature.vertical.model.LastPlayedTabState
import dev.infusion.feature.vertical.model.PickerRow
import dev.infusion.feature.vertical.model.PickerRowState

data class AutoplaySelection(
    val policy: SourceAutoplayPolicy,
    val preferJellyfin: Boolean,
    val jellyfinSourceId: String? = null,
) {

    val enabled: Boolean get() = policy.enabled

    val preferJellyfinActive: Boolean get() = policy.usesPreferJellyfin && preferJellyfin
}

sealed interface AutoplayDecision {

    data object Wait : AutoplayDecision

    data class Winner(val key: String) : AutoplayDecision

    data object None : AutoplayDecision
}

object AutoplaySelector {

    fun decide(
        plan: AutoplaySelection,
        selectionOrder: List<PickerRow>,
        allOrdered: List<PickerRow>,
        jellyfinTerminal: Boolean,
        complete: Boolean,
        lastPlayedRecord: LastPlayedSource? = null,
        lastPlayedLookupComplete: Boolean = false,
    ): AutoplayDecision {
        if (!plan.enabled) return AutoplayDecision.None

        val jellyfinId = plan.jellyfinSourceId
        val isJellyfin: (PickerRow) -> Boolean = { jellyfinId != null && it.providerKey == jellyfinId }

        if (plan.preferJellyfinActive && jellyfinId != null) {
            val winner = selectionOrder.firstOrNull { isJellyfin(it) && isEligible(it) }
            if (winner != null) return AutoplayDecision.Winner(winner.key)

            if (!jellyfinTerminal) return AutoplayDecision.Wait
        }

        return when (plan.policy) {
            SourceAutoplayPolicy.OFF -> AutoplayDecision.None

            SourceAutoplayPolicy.FIRST_RESPONDING_ADDON -> {
                val winner = selectionOrder.firstOrNull { !isJellyfin(it) && isEligible(it) }
                when {
                    winner != null -> AutoplayDecision.Winner(winner.key)

                    complete -> AutoplayDecision.None
                    else -> AutoplayDecision.Wait
                }
            }

            SourceAutoplayPolicy.FIRST_COMBINED_ADDON_RESULT -> {
                if (!complete) {
                    AutoplayDecision.Wait
                } else {
                    val winner = allOrdered.firstOrNull { !isJellyfin(it) && isEligible(it) }
                    if (winner != null) AutoplayDecision.Winner(winner.key) else AutoplayDecision.None
                }
            }

            SourceAutoplayPolicy.LAST_PLAYED -> decideLastPlayed(
                selectionOrder = selectionOrder,
                complete = complete,
                lastPlayedRecord = lastPlayedRecord,
                lastPlayedLookupComplete = lastPlayedLookupComplete,
            )
        }
    }

    private fun decideLastPlayed(
        selectionOrder: List<PickerRow>,
        complete: Boolean,
        lastPlayedRecord: LastPlayedSource?,
        lastPlayedLookupComplete: Boolean,
    ): AutoplayDecision {

        if (!lastPlayedLookupComplete) return AutoplayDecision.Wait
        val record = lastPlayedRecord

            ?: return AutoplayDecision.None

        val rememberedRows = selectionOrder.filter { it.providerKey == record.sourceId }
        val matched = LastPlayedMatcher.resolve(
            record = record,
            sourceRows = rememberedRows,
            providerStatus = null,
            resolutionComplete = complete,
        ) as? LastPlayedTabState.Matched

        val winner = matched?.candidate?.let { established ->
            selectionOrder.firstOrNull { row ->
                (row.state as? PickerRowState.Ready)?.candidate?.candidateId == established.candidateId
            }
        }
        return when {
            winner != null -> AutoplayDecision.Winner(winner.key)

            complete -> AutoplayDecision.None
            else -> AutoplayDecision.Wait
        }
    }

    private fun isEligible(row: PickerRow): Boolean = row.state is PickerRowState.Ready
}
