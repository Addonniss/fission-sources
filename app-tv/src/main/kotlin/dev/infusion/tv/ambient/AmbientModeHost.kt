package dev.infusion.tv.ambient

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import dev.infusion.core.model.MediaArtworkRef
import dev.infusion.feature.vertical.media.CanonicalHeroUi
import dev.infusion.feature.vertical.music.MusicQueuePhase
import dev.infusion.feature.vertical.model.DetailsArtwork
import dev.infusion.tv.di.AppContainer
import dev.infusion.tv.di.RetainedHomeTabState
import dev.infusion.tv.ui.presentation.IdentityMetadataState
import dev.infusion.tv.ui.presentation.tvBrowseNonRailInset
import dev.infusion.tv.ui.screens.HeroPosterPresentation
import dev.infusion.tv.ui.screens.HomeHeroCandidate
import dev.infusion.tv.ui.screens.HomeHeroIdentityColumn
import dev.infusion.tv.ui.screens.HomeHeroMetadataStateHolder
import dev.infusion.tv.ui.screens.HomeHeroRotation
import dev.infusion.tv.ui.screens.HomeHeroSpotlight
import dev.infusion.tv.ui.screens.HomeSpotlightStateHolder
import dev.infusion.tv.ui.screens.TvCanonicalHero
import dev.infusion.tv.ui.screens.TvDetailsHeroCanvas
import dev.infusion.tv.ui.screens.homeHeroArtworkRef
import dev.infusion.tv.ui.screens.rememberHomeHeroArtwork
import dev.infusion.tv.ui.theme.InfusionTvScaleCalibration
import kotlinx.coroutines.delay

@Composable
internal fun AmbientModeHost(container: AppContainer) {
    val active by container.ambientModeController.active.collectAsStateWithLifecycle()
    if (!active) return

    val retained = container.existingRetainedHomeTabState() ?: return
    AmbientSpotlightPresentation(container = container, retained = retained)
}

@Composable
private fun AmbientSpotlightPresentation(
    container: AppContainer,
    retained: RetainedHomeTabState,
) {
    val presentation by retained.presentation.state.collectAsStateWithLifecycle()
    val spotlight = retained.spotlight
    val drawn = spotlight.drawn.orEmpty()
    if (drawn.isEmpty()) return
    val index = spotlight.index.coerceIn(0, drawn.lastIndex)
    val featured = drawn[index]
    val featuredArtworkRef = homeHeroArtworkRef(featured)

    val autoRollMs = HomeHeroRotation.intervalMs(presentation.spotlightAutoRollSeconds)
    LaunchedEffect(autoRollMs, drawn.size) {
        if (!HomeHeroRotation.canRotate(autoRollMs, drawn.size, suspended = false)) return@LaunchedEffect
        var waitMs = HomeHeroRotation.firstAdvanceMs(autoRollMs)
        while (true) {
            delay(waitMs)
            waitMs = autoRollMs
            val next = HomeHeroSpotlight.nextIndex(spotlight.drawn.orEmpty().size, spotlight.index)
            if (next != spotlight.index) spotlight.index = next
        }
    }

    val scope = rememberCoroutineScope()
    val metadata = remember {
        HomeHeroMetadataStateHolder(
            scope = scope,
            factory = container.homeHeroMetadataFactory,
            presentationCache = container.heroPresentationCache,
        )
    }
    DisposableEffect(metadata) { onDispose { metadata.release() } }
    LaunchedEffect(featured.key) {
        metadata.feature(featured.key, featured.anchor, featured.preview)
    }
    val heroPresentation = metadata.presentation.collectAsStateWithLifecycle().value
    val canonicalHero = heroPresentation.hero
    val metadataState = heroPresentation.metadata

    AmbientSpotlightView(
        hero = canonicalHero,
        metadataState = metadataState,
        featured = featured,
        artworkRef = featuredArtworkRef,
        retention = spotlight,
        setSize = drawn.size,
        index = index,
    )
}

@Composable
internal fun AmbientSpotlightView(
    hero: CanonicalHeroUi?,
    metadataState: IdentityMetadataState,
    featured: HomeHeroCandidate,
    artworkRef: MediaArtworkRef?,
    retention: HomeSpotlightStateHolder?,
    setSize: Int,
    index: Int,
) {
    BoxWithConstraints(

        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        val viewportHeight = maxHeight
        val density = LocalDensity.current
        val viewportTarget: IntSize = with(density) {
            IntSize(maxWidth.roundToPx(), maxHeight.roundToPx())
        }

        val heroArtwork = rememberHomeHeroArtwork(
            incoming = artworkRef,
            viewportTarget = viewportTarget,
            retention = retention,
        )
        TvDetailsHeroCanvas(
            hero = hero,
            primarySettled = metadataState == IdentityMetadataState.SETTLED,
            underlay = DetailsArtwork(ref = heroArtwork),
            scrolledPastHero = false,

            readabilityRamps = false,

            posterPresentation = HeroPosterPresentation.Corner,
        )
        TvCanonicalHero(
            hero = hero,
            titleFallback = featured.preview.displayTitle,

            modifier = Modifier
                .fillMaxSize()
                .tvBrowseNonRailInset(),

            minHeight = viewportHeight,
            logoWidthFractionOfScreen = InfusionTvScaleCalibration.ClearLogo.MaxScreenWidthFraction,
            logoOverrideLocator = featured.collectionLogoLocator,
            headingMetadata = metadataState,
        ) {
            HomeHeroIdentityColumn(
                hero = hero,
                preview = featured.preview,
                spotlightSize = setSize,
                spotlightIndex = index,

                showDots = false,
            )
        }
    }
}

@Composable
internal fun AmbientModeScreenAwakeHold(awake: Boolean) {
    val view = LocalView.current
    var owned by remember { mutableStateOf(false) }
    SideEffect {
        if (awake) {

            view.keepScreenOn = true
            owned = true
        } else if (owned) {
            view.keepScreenOn = false
            owned = false
        }
    }

    LaunchedEffect(awake) {
        if (!awake) return@LaunchedEffect
        withFrameNanos { }
        view.keepScreenOn = true
        owned = true
    }
    DisposableEffect(view) {
        onDispose {
            if (owned) {
                view.keepScreenOn = false
                owned = false
            }
        }
    }
}

@Composable
internal fun AmbientModeEligibilityBinder(container: AppContainer) {
    val controller = container.ambientModeController
    val playbackActive by container.videoPlaybackMediaSession.destinationActive
        .collectAsStateWithLifecycle()
    val musicState by container.musicQueueStateHolder.state.collectAsStateWithLifecycle()

    val retainedRevision by container.retainedHomeTabRevision.collectAsStateWithLifecycle()
    val retained = remember(retainedRevision) { container.existingRetainedHomeTabState() }
    val preferences by (retained?.presentation?.state ?: remember { kotlinx.coroutines.flow.MutableStateFlow(dev.infusion.feature.vertical.home.HomePresentationPreferences()) })
        .collectAsStateWithLifecycle()
    val preferencesRead by (retained?.presentation?.preferencesRead
        ?: remember { kotlinx.coroutines.flow.MutableStateFlow(false) })
        .collectAsStateWithLifecycle()

    val drawnSize = retained?.spotlight?.drawn?.size ?: 0
    val appliedSource = retained?.spotlight?.appliedSource
    val profileId = container.activeProfileId

    val trailerActive by container.trailerSurfaceActive.collectAsStateWithLifecycle()
    val audioActive = musicState.current != null && musicState.phase in ACTIVE_AUDIO_PHASES

    val spotlightUsable = drawnSize > 0 && appliedSource == preferences.spotlightSource

    LaunchedEffect(playbackActive, audioActive, profileId, preferencesRead, preferences, drawnSize, appliedSource, spotlightUsable, trailerActive) {
        controller.setPlayback(playbackActive = playbackActive || audioActive, trailerActive = trailerActive)
        controller.setPreferences(
            profileId = profileId,
            preferencesRead = preferencesRead,
            showSpotlight = preferences.showSpotlight,
            ambientMinutes = preferences.spotlightAmbientMinutes,
            spotlightUsable = spotlightUsable,
        )
    }
}

private val ACTIVE_AUDIO_PHASES = setOf(
    MusicQueuePhase.PREPARING,
    MusicQueuePhase.PLAYING,
    MusicQueuePhase.PAUSED,
)
