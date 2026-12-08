package dev.infusion.tv.ambient

import androidx.compose.runtime.staticCompositionLocalOf
import dev.infusion.core.domain.home.SpotlightAmbientInterval
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class AmbientModeController(
    private val scope: CoroutineScope,

    private val clock: () -> Long,
) {

    private val _active = MutableStateFlow(false)

    val active: StateFlow<Boolean> = _active.asStateFlow()

    private val _screenAwake = MutableStateFlow(false)

    val screenAwake: StateFlow<Boolean> = _screenAwake.asStateFlow()

    private var eligibility = AmbientModeEligibility()

    private var lastInteractionMs: Long = clock()

    private var deadline: Job? = null

    private var generation: Long = 0L

    fun setForeground(foreground: Boolean) {
        apply(eligibility.copy(foreground = foreground))
    }

    fun setPlayback(playbackActive: Boolean, trailerActive: Boolean) {
        apply(eligibility.copy(playbackActive = playbackActive, trailerActive = trailerActive))
    }

    fun setPreferences(
        profileId: String?,
        preferencesRead: Boolean,
        showSpotlight: Boolean,
        ambientMinutes: Int,
        spotlightUsable: Boolean,
    ) {
        apply(
            eligibility.copy(
                profileId = profileId,
                preferencesRead = preferencesRead,
                showSpotlight = showSpotlight,
                ambientMinutes = ambientMinutes,
                spotlightUsable = spotlightUsable,
            ),
        )
    }

    fun noteInteraction() {
        if (_active.value) return
        lastInteractionMs = clock()
        rearm()
    }

    fun dismiss() {
        if (_active.value) _active.value = false
        lastInteractionMs = clock()
        rearm()
    }

    fun dispose() {
        generation += 1L
        deadline?.cancel()
        deadline = null
        if (_active.value) _active.value = false
        _screenAwake.value = false
    }

    private fun apply(next: AmbientModeEligibility) {
        val previous = eligibility
        if (next == previous) return
        eligibility = next

        val wasBlocked = previous.blocked
        val isBlocked = next.blocked
        val becameEligibleParent = !previous.parentEnabled && next.parentEnabled
        val profileChanged = previous.profileId != next.profileId
        if ((wasBlocked && !isBlocked) || profileChanged || becameEligibleParent) {
            lastInteractionMs = clock()
        }
        if (_active.value && (!next.presentationEligible || profileChanged)) {

            _active.value = false
        }
        rearm()
    }

    private fun rearm() {
        generation += 1L
        deadline?.cancel()
        deadline = null
        _screenAwake.value = _active.value || eligibility.armable
        if (_active.value || !eligibility.armable) return
        val myGeneration = generation
        deadline = scope.launch {
            val remaining = lastInteractionMs + eligibility.intervalMs - clock()
            if (remaining > 0L) delay(remaining)

            if (myGeneration != generation) return@launch
            if (_active.value) return@launch
            if (!eligibility.presentationEligible) return@launch
            _active.value = true
            _screenAwake.value = true
        }
    }
}

internal data class AmbientModeEligibility(
    val foreground: Boolean = false,
    val playbackActive: Boolean = false,
    val trailerActive: Boolean = false,
    val profileId: String? = null,
    val preferencesRead: Boolean = false,
    val showSpotlight: Boolean = false,
    val ambientMinutes: Int = 0,
    val spotlightUsable: Boolean = false,
) {

    val blocked: Boolean get() = !foreground || playbackActive || trailerActive

    val parentEnabled: Boolean
        get() = showSpotlight && SpotlightAmbientInterval.armsDeadline(ambientMinutes)

    val armable: Boolean
        get() = !blocked &&
            profileId != null &&
            preferencesRead &&
            showSpotlight &&
            SpotlightAmbientInterval.armsDeadline(ambientMinutes) &&
            spotlightUsable

    val intervalMs: Long get() = SpotlightAmbientInterval.intervalMs(ambientMinutes)

    val presentationEligible: Boolean get() = armable
}

internal val LocalSpotlightAmbientVisible = staticCompositionLocalOf { false }
