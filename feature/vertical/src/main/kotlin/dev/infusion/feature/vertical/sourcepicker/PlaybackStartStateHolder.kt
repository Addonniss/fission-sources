package dev.infusion.feature.vertical.sourcepicker

import dev.infusion.core.domain.candidate.CandidateResolverPort
import dev.infusion.core.domain.candidate.ResolutionPhase
import dev.infusion.core.domain.catalog.LastPlayedSource
import dev.infusion.core.model.EditionId
import dev.infusion.core.model.PlayableCandidate
import dev.infusion.core.model.TitleId
import dev.infusion.core.model.playback.PlaybackFailure
import dev.infusion.core.playback.api.SourceAutoplayPolicy
import dev.infusion.feature.vertical.model.PickerRow
import dev.infusion.feature.vertical.model.PickerRowState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface PlaybackStartPhase {
    data object Resolving : PlaybackStartPhase
    data class Selected(val candidate: PlayableCandidate) : PlaybackStartPhase
    data object ManualFallback : PlaybackStartPhase
    data class Failed(val failure: PlaybackFailure) : PlaybackStartPhase
}

class PlaybackStartStateHolder(
    private val titleId: TitleId,
    private val editionId: EditionId?,
    private val resolver: CandidateResolverPort,
    private val plan: AutoplaySelection,
    private val scope: CoroutineScope,

    private val lastPlayedProfileId: String? = null,
    private val lastPlayedUnitKey: String? = null,
    private val lastPlayedLookup: (suspend (profileId: String, unitKey: String) -> LastPlayedSource?)? = null,
) {

    data class State(val phase: PlaybackStartPhase = PlaybackStartPhase.Resolving)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    val jellyfinSourceId: String? get() = plan.jellyfinSourceId

    private val stateLock = Any()

    private var resolveJob: Job? = null
    private var lastPlayedJob: Job? = null
    private var rows: List<PickerRow> = emptyList()
    private var existingTerminal = false
    private var resolutionComplete = false
    private var committed = false
    private var lastPlayedRecord: LastPlayedSource? = null
    private var lastPlayedLookupComplete = false

    init {
        start()
    }

    fun start() {
        synchronized(stateLock) {
            resolveJob?.cancel()
            lastPlayedJob?.cancel()
            resolveJob = null
            lastPlayedJob = null
            rows = emptyList()
            existingTerminal = false
            resolutionComplete = false
            committed = false
            lastPlayedRecord = null
            lastPlayedLookupComplete = false
            _state.value = State(PlaybackStartPhase.Resolving)
        }
        if (plan.policy == SourceAutoplayPolicy.LAST_PLAYED) {
            startLastPlayedLookup()
        } else {
            startResolution()
        }
    }

    private fun startResolution() {
        val job = scope.launch {
            resolver.resolve(titleId, editionId).collect { phase ->
                if (committed) return@collect
                when (phase) {
                    is ResolutionPhase.Loading -> Unit
                    is ResolutionPhase.Candidates -> onCandidates(phase)
                    is ResolutionPhase.Failed -> commit(PlaybackStartPhase.Failed(phase.failure))
                }
            }
        }
        synchronized(stateLock) {

            if (committed) job.cancel() else resolveJob = job
        }
    }

    private fun onCandidates(phase: ResolutionPhase.Candidates) {
        synchronized(stateLock) {
            if (!committed) {
                rows = SourceCandidateProjection.mergeRows(rows, phase.candidates, phase.complete)
                resolutionComplete = phase.complete

                existingTerminal = existingTerminal || phase.existingTerminal
                evaluate()
            }
        }
    }

    private fun startLastPlayedLookup() {
        val profileId = lastPlayedProfileId
        val unitKey = lastPlayedUnitKey
        val lookup = lastPlayedLookup
        if (profileId == null || unitKey == null || lookup == null) {

            synchronized(stateLock) {
                lastPlayedLookupComplete = true
                if (!committed) commit(PlaybackStartPhase.ManualFallback)
            }
            return
        }
        lastPlayedJob = scope.launch {
            val record = try {
                lookup(profileId, unitKey)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Throwable) {
                null
            }
            val resolveNow = synchronized(stateLock) {
                if (committed) {
                    false
                } else {
                    lastPlayedRecord = record
                    lastPlayedLookupComplete = true

                    if (record == null) {
                        commit(PlaybackStartPhase.ManualFallback)
                        false
                    } else {
                        true
                    }
                }
            }
            if (resolveNow) startResolution()
        }
    }

    private fun evaluate() {
        val decision = AutoplaySelector.decide(
            plan = plan,
            selectionOrder = rows,
            allOrdered = SourceCandidateProjection.allOrderedBySizeDescending(rows),
            jellyfinTerminal = existingTerminal || resolutionComplete,
            complete = resolutionComplete,
            lastPlayedRecord = lastPlayedRecord,
            lastPlayedLookupComplete = lastPlayedLookupComplete,
        )
        when (decision) {
            is AutoplayDecision.Winner -> {
                val candidate = rows.firstOrNull { it.key == decision.key }
                    ?.let { (it.state as? PickerRowState.Ready)?.candidate }

                if (candidate != null) commit(PlaybackStartPhase.Selected(candidate))
            }
            AutoplayDecision.None -> {

                commit(PlaybackStartPhase.ManualFallback)
            }
            AutoplayDecision.Wait -> Unit
        }
    }

    private fun commit(phase: PlaybackStartPhase) {
        if (committed) return
        committed = true
        _state.value = State(phase)
        resolveJob?.cancel()
        lastPlayedJob?.cancel()
    }

    fun cancel() {
        synchronized(stateLock) {
            committed = true
            resolveJob?.cancel()
            lastPlayedJob?.cancel()
        }
    }
}
