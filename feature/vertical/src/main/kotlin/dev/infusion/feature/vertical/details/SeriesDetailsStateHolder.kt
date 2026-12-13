package dev.infusion.feature.vertical.details

import dev.infusion.core.domain.catalog.CatalogEntry
import dev.infusion.core.domain.catalog.CatalogImage
import dev.infusion.core.domain.catalog.CatalogPage
import dev.infusion.core.domain.catalog.CatalogPort
import dev.infusion.core.domain.watch.EpisodeCatalogEntry
import dev.infusion.core.domain.watch.NextUnwatchedDerivation
import dev.infusion.core.domain.watch.SeriesContinuationDemand
import dev.infusion.core.domain.watch.WatchStateRepository
import dev.infusion.core.model.TitleId
import dev.infusion.core.model.watch.WatchKey
import dev.infusion.core.model.watch.WatchState
import dev.infusion.core.model.watch.WatchStatus
import dev.infusion.feature.vertical.model.EpisodeIdentityUi
import dev.infusion.feature.vertical.model.EpisodeRowUi
import dev.infusion.feature.vertical.model.SeasonEpisodesPhase
import dev.infusion.feature.vertical.model.SeriesDetailsUiState
import dev.infusion.feature.vertical.model.SeriesHierarchyPhase
import dev.infusion.feature.vertical.model.SeriesSeasonUi
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class SeriesDetailsStateHolder(
    private val titleId: TitleId,
    private val catalog: CatalogPort,
    private val watchStateRepository: WatchStateRepository,
    private val scope: CoroutineScope,
    refresh: (suspend () -> Unit)? = null,

    private val resolveArtwork: (suspend () -> CatalogImage?)? = null,

    private val hierarchyFailureProvider: (suspend () -> SeriesHierarchyPhase.Failed?)? = null,

    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,

    private val watchedStateDemand: WatchedStateDemand = WatchedStateDemand.None,

    private val additionalHierarchies: List<CatalogPort> = emptyList(),
) {

    private val _state = MutableStateFlow(SeriesDetailsUiState(titleId = titleId))
    val state: StateFlow<SeriesDetailsUiState> = _state

    private var detailsArrived = false
    private var hierarchyAttempts = 0

    private var seasonSelectionIsUserOwned = false

    private val walkMutex = Mutex()
    private val seasonPages = mutableMapOf<String, CatalogPage?>()
    private val walkedSeasons = mutableMapOf<Int, List<Int>>()

    private fun beginHierarchyAttempt() {
        seasonPages.clear()
        walkedSeasons.clear()
    }

    @Volatile
    private var hierarchySources: List<HierarchySource> = emptyList()

    fun demandSeasonPlayability(seasonNumber: Int) {
        scope.launch {
            walkMutex.withLock { ensureSeasonProjectedLocked(seasonNumber) }
        }
    }

    fun retry() {

        hierarchyAttempts = 0
        scope.launch { loadHierarchy() }
    }

    init {
        val action = refresh
        if (action != null) {
            scope.launch { withContext(ioDispatcher) { action() } }
        }

        scope.launch {
            catalog.observeTitleDetails(titleId).collect { details ->
                if (details != null) {
                    _state.update { current ->
                        current.copy(
                            title = details.title.displayTitle,
                            kindLabel = details.title.kind.name.lowercase(),
                            year = details.title.year,
                            sourceLabel = details.availability.firstOrNull()?.let { "from ${it.kind.name.lowercase()}" },
                            synopsis = details.title.synopsis,

                            genres = details.title.genres,
                            rating = details.title.rating,
                        )
                    }

                    detailsArrived = true
                    reattemptHierarchyIfUnresolved()
                }
            }
        }

        scope.launch { loadHierarchy() }

        scope.launch {
            combine(watchStateRepository.observeAll(), _state) { watchStates, state ->
                watchStates to state.episodesByKey
            }.collect { (watchStates, _) ->

                settleContinuationDemand(watchStates)
                val current = _state.value
                val byKey = watchStates.associateBy { it.watchKey }
                val nextUnwatched = NextUnwatchedDerivation.deriveNextUnwatched(
                    current.episodesByKey.values.toList(),
                    byKey,
                )

                val nextUnwatchedUi = nextUnwatched?.let {
                    EpisodeIdentityUi(
                        seriesTitleId = it.seriesTitleId,
                        seasonNumber = it.seasonNumber,
                        episodeNumber = it.episodeNumber,
                        episodeTitleId = it.episodeTitleId,
                    )
                }
                _state.update { state ->
                    state.copy(
                        nextUnwatched = nextUnwatchedUi,
                        episodes = state.episodes.map { row ->
                            row.copy(
                                watchedStatus = watchedOf(byKey[WatchKey.episode(titleId, row.seasonNumber, row.episodeNumber)]),
                            )
                        },
                    )
                }

                autoOpenContinuationSeason(nextUnwatchedUi)
            }
        }

        val artwork = resolveArtwork
        if (artwork != null) {
            scope.launch {
                val img = withContext(ioDispatcher) { artwork() }
                _state.update { it.copy(artworkBytes = img?.bytes) }
            }
        }
    }

    fun selectSeason(seasonNumber: Int) {
        seasonSelectionIsUserOwned = true
        applySeasonSelection(seasonNumber)
    }

    private fun applySeasonSelection(seasonNumber: Int) {
        scope.launch {
            _state.update { current ->
                current.copy(
                    selectedSeasonNumber = seasonNumber,

                    episodes = emptyList(),
                    episodesPhase = SeasonEpisodesPhase.Loading,
                )
            }
            walkMutex.withLock {
                loadEpisodesLocked(seasonNumber)
            }
        }
    }

    private fun autoOpenContinuationSeason(continuation: EpisodeIdentityUi?) {
        if (continuation == null) return
        if (seasonSelectionIsUserOwned) return
        val current = _state.value
        val seasonNumber = continuation.seasonNumber
        if (current.seasons.none { it.seasonNumber == seasonNumber }) return
        if (current.selectedSeasonNumber == seasonNumber) return

        _state.update { state -> state.copy(initialFocusKey = "season:$seasonNumber") }
        applySeasonSelection(seasonNumber)
    }

    private fun reattemptHierarchyIfUnresolved() {
        if (!detailsArrived) return
        if (hierarchyAttempts >= MAX_HIERARCHY_ATTEMPTS) return
        if (_state.value.hierarchy !is SeriesHierarchyPhase.Empty) return
        scope.launch { loadHierarchy() }
    }

    private suspend fun loadHierarchy() = walkMutex.withLock { loadHierarchyLocked() }

    private suspend fun loadHierarchyLocked() {

        beginHierarchyAttempt()

        _state.update { it.copy(hierarchy = SeriesHierarchyPhase.Loading) }
        hierarchyAttempts += 1
        val seriesNativeId = withContext(ioDispatcher) { catalog.nativeItemIdFor(titleId) }
        if (seriesNativeId == null) {

            publishUnresolvedHierarchy()
            return
        }
        val childrenPage = withContext(ioDispatcher) { catalog.children(seriesNativeId, 0, 200) }
        if (childrenPage == null) {

            publishUnresolvedHierarchy()
            return
        }
        val seasons = childrenPage.entries
        val seasonRows = seasons.mapNotNull { season ->
            val seasonNumber = season.seasonNumber ?: return@mapNotNull null
            val seasonNative = season.nativeItemId.takeIf { it.isNotBlank() }
            val episodeCount = season.childCount ?: seasonNative?.let {
                withContext(ioDispatcher) { catalog.children(it, 0, 1)?.totalCount }
            }
            SeriesSeasonUi(
                key = "season:$seasonNumber",
                seasonNumber = seasonNumber,
                title = season.displayTitle,
                episodeCount = episodeCount,
                seasonTitleId = season.titleId,
                nativeItemId = seasonNative,
            )
        }

        hierarchySources = buildHierarchySources(seasons)
        val settlement = settleContinuationDemandLocked(currentWatchStates())
        if (settlement.unavailableSeason != null) {

            publishUnresolvedHierarchy(seasonFailure = settlement.unavailableFailure)
            return
        }
        val episodesByKey = settlement.episodes

        val firstSeason = seasonRows.firstOrNull()
        _state.update { current ->
            current.copy(

                hierarchy = if (seasonRows.isEmpty()) SeriesHierarchyPhase.Empty else SeriesHierarchyPhase.Loaded,
                seasons = seasonRows,

                selectedSeasonNumber = firstSeason?.seasonNumber,
                episodesByKey = episodesByKey,
                initialFocusKey = firstSeason?.key ?: "back",
            )
        }

        if (seasonRows.isEmpty()) reattemptHierarchyIfUnresolved()

        firstSeason?.seasonNumber?.let { seasonNumber ->
            loadEpisodesLocked(seasonNumber)
        }

    }

    private data class HierarchySource(
        val port: CatalogPort,

        val seasons: Map<Int, String>,
    )

    private suspend fun buildHierarchySources(baseSeasons: List<CatalogEntry>): List<HierarchySource> {
        val sources = ArrayList<HierarchySource>(1 + additionalHierarchies.size)
        sources += HierarchySource(catalog, seasonAddresses(baseSeasons))
        for (extra in additionalHierarchies) {
            val extraNative = withContext(ioDispatcher) { extra.nativeItemIdFor(titleId) }
                ?.takeIf { it.isNotBlank() } ?: continue
            val extraSeasons = withContext(ioDispatcher) {
                extra.children(extraNative, 0, 200)?.entries ?: emptyList()
            }
            if (extraSeasons.isEmpty()) continue
            sources += HierarchySource(extra, seasonAddresses(extraSeasons))
        }
        return sources
    }

    private fun seasonAddresses(seasons: List<CatalogEntry>): Map<Int, String> {
        val addresses = LinkedHashMap<Int, String>()
        for (season in seasons) {
            val number = season.seasonNumber ?: continue
            val native = season.nativeItemId.takeIf { it.isNotBlank() } ?: continue
            addresses[number] = native
        }
        return addresses
    }

    private suspend fun settleContinuationDemandLocked(
        watchStates: List<WatchState>,
    ): ContinuationSettlement {
        val merged = LinkedHashMap(_state.value.episodesByKey)
        val available = hierarchySources.flatMap { it.seasons.keys }.distinct().sorted()
        if (available.isEmpty()) return ContinuationSettlement(merged)
        val statuses = seriesWatchStatuses(watchStates)

        var remaining = available.size + 1
        while (remaining-- > 0) {
            val next = SeriesContinuationDemand.nextSeasonToWalk(available, statuses, walkedSeasons)
                ?: break
            when (val walked = walkSeasonLocked(next)) {
                is SeasonWalk.Walked -> for ((key, entry) in walked.episodes) merged.putIfAbsent(key, entry)
                is SeasonWalk.Unavailable -> return ContinuationSettlement(
                    merged,
                    unavailableSeason = next,
                    unavailableFailure = walked.failure,
                )
            }
        }
        return ContinuationSettlement(merged)
    }

    private class ContinuationSettlement(
        val episodes: Map<WatchKey, EpisodeCatalogEntry>,
        val unavailableSeason: Int? = null,
        val unavailableFailure: SeriesHierarchyPhase.Failed? = null,
    )

    private fun seriesWatchStatuses(watchStates: List<WatchState>): Map<Pair<Int, Int>, WatchStatus> {
        val statuses = LinkedHashMap<Pair<Int, Int>, WatchStatus>()
        for (state in watchStates) {
            val key = state.watchKey
            if (key.seriesId != titleId) continue
            val season = key.seasonNumber ?: continue
            val episode = key.episodeNumber ?: continue
            statuses[season to episode] = state.status
        }
        return statuses
    }

    private suspend fun settleContinuationDemand(watchStates: List<WatchState>) {
        if (hierarchySources.isEmpty()) return
        walkMutex.withLock {
            val before = _state.value.episodesByKey
            val settlement = settleContinuationDemandLocked(watchStates)
            if (settlement.unavailableSeason != null) return
            val merged = settlement.episodes
            if (merged != before) {
                _state.update { it.copy(episodesByKey = merged) }
            }
        }
    }

    private suspend fun currentWatchStates(): List<WatchState> =
        withContext(ioDispatcher) { watchStateRepository.observeAll().first() }

    private sealed interface SeasonWalk {

        class Walked(val episodes: Map<WatchKey, EpisodeCatalogEntry>) : SeasonWalk

        class Unavailable(val failure: SeriesHierarchyPhase.Failed?) : SeasonWalk
    }

    private suspend fun walkSeasonLocked(seasonNumber: Int): SeasonWalk {
        val sources = hierarchySources
        if (sources.isEmpty()) return SeasonWalk.Walked(emptyMap())
        val byKey = LinkedHashMap<WatchKey, EpisodeCatalogEntry>()
        var stated = 0
        var answered = 0
        var failure: SeriesHierarchyPhase.Failed? = null
        for (source in sources) {
            val seasonNative = source.seasons[seasonNumber] ?: continue
            stated += 1
            val page = seasonPageLocked(source.port, seasonNative)
            if (page == null) {
                val classified = classifiedFailure()
                if (classified == null) answered += 1 else failure = classified
                continue
            }
            answered += 1
            projectEpisodes(page.entries, seasonNumber, byKey)
        }

        if (stated == 0) return SeasonWalk.Walked(emptyMap())
        if (answered == 0) return SeasonWalk.Unavailable(failure)
        walkedSeasons[seasonNumber] = byKey.keys.mapNotNull { it.episodeNumber }.sorted()
        return SeasonWalk.Walked(byKey)
    }

    private suspend fun classifiedFailure(): SeriesHierarchyPhase.Failed? {
        val provider = hierarchyFailureProvider ?: return null
        return withContext(ioDispatcher) { provider() }
    }

    private suspend fun ensureSeasonProjectedLocked(seasonNumber: Int) {
        if (walkedSeasons.containsKey(seasonNumber)) return
        val walked = walkSeasonLocked(seasonNumber)
        if (walked !is SeasonWalk.Walked || walked.episodes.isEmpty()) return
        _state.update { current ->
            val merged = LinkedHashMap(current.episodesByKey)
            for ((key, entry) in walked.episodes) merged.putIfAbsent(key, entry)
            current.copy(episodesByKey = merged)
        }
    }

    private suspend fun seasonPageLocked(port: CatalogPort, seasonNative: String): CatalogPage? {
        if (seasonPages.containsKey(seasonNative)) return seasonPages[seasonNative]
        val page = withContext(ioDispatcher) { port.children(seasonNative, 0, 200) }
        seasonPages[seasonNative] = page
        return page
    }

    private fun projectEpisodes(
        rows: List<CatalogEntry>,
        seasonNumber: Int,
        into: MutableMap<WatchKey, EpisodeCatalogEntry>,
    ) {
        for (episode in rows) {
            val episodeNumber = episode.episodeNumber ?: continue
            val episodeTitleId = episode.titleId ?: continue
            into.putIfAbsent(
                WatchKey.episode(titleId, seasonNumber, episodeNumber),
                EpisodeCatalogEntry(
                    seriesTitleId = titleId,
                    seasonNumber = seasonNumber,
                    episodeNumber = episodeNumber,
                    episodeTitleId = episodeTitleId,
                    displayTitle = episode.displayTitle,
                ),
            )
        }
    }

    private fun forgetHierarchySources() {
        hierarchySources = emptyList()
    }

    private suspend fun publishUnresolvedHierarchy(seasonFailure: SeriesHierarchyPhase.Failed? = null) {
        val failure = seasonFailure ?: hierarchyFailureProvider?.let { withContext(ioDispatcher) { it() } }
        if (failure != null) {
            _state.update { current ->
                current.copy(
                    hierarchy = failure,
                    seasons = emptyList(),
                    episodesByKey = emptyMap(),
                    initialFocusKey = "retry",

                    episodes = if (seasonFailure == null) current.episodes else emptyList(),
                    episodesPhase = if (seasonFailure == null) {
                        current.episodesPhase
                    } else {
                        SeasonEpisodesPhase.Failed(seasonFailure.message)
                    },
                )
            }
        } else {
            _state.update {
                it.copy(
                    hierarchy = SeriesHierarchyPhase.Empty,
                    seasons = emptyList(),
                    episodesByKey = emptyMap(),
                    initialFocusKey = "back",
                )
            }
        }
        forgetHierarchySources()
        reattemptHierarchyIfUnresolved()
    }

    private suspend fun loadEpisodesLocked(seasonNumber: Int) {

        ensureSeasonProjectedLocked(seasonNumber)
        val seasonRow = _state.value.seasons.firstOrNull { it.seasonNumber == seasonNumber }
        val seasonNative = seasonRow?.nativeItemId?.takeIf { it.isNotBlank() }
        if (seasonNative == null) {
            publishEpisodes(seasonNumber, emptyList(), SeasonEpisodesPhase.Empty)
            return
        }

        val page = seasonPageLocked(catalog, seasonNative)
        if (page == null) {
            val failure = hierarchyFailureProvider?.let { withContext(ioDispatcher) { it() } }
            publishEpisodes(
                seasonNumber = seasonNumber,
                episodes = emptyList(),
                phase = if (failure != null) {
                    SeasonEpisodesPhase.Failed(failure.message)
                } else {
                    SeasonEpisodesPhase.Empty
                },
            )
            return
        }
        val projected = page.entries.mapNotNull { episode ->
            val episodeNumber = episode.episodeNumber ?: return@mapNotNull null
            val episodeTitleId = episode.titleId ?: return@mapNotNull null
            EpisodeRowUi(
                key = "episode:$seasonNumber:$episodeNumber",
                titleId = episodeTitleId,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
                displayTitle = episode.displayTitle,
                watchedStatus = dev.infusion.feature.vertical.model.WatchedDisplay.Unseen,
                nativeItemId = episode.nativeItemId.takeIf { it.isNotBlank() },
            )
        }
        publishEpisodes(
            seasonNumber = seasonNumber,
            episodes = projected,
            phase = if (projected.isEmpty()) SeasonEpisodesPhase.Empty else SeasonEpisodesPhase.Loaded,
        )
    }

    private fun publishEpisodes(
        seasonNumber: Int,
        episodes: List<EpisodeRowUi>,
        phase: SeasonEpisodesPhase,
    ) {
        _state.update { current ->
            if (current.selectedSeasonNumber != seasonNumber) {
                current
            } else {
                current.copy(episodes = episodes, episodesPhase = phase)
            }
        }

        if (_state.value.selectedSeasonNumber == seasonNumber && episodes.isNotEmpty()) {
            watchedStateDemand.demandAll(
                episodes.map { WatchKey.episode(titleId, it.seasonNumber, it.episodeNumber) },
            )
        }
    }

    private fun watchedOf(state: dev.infusion.core.model.watch.WatchState?): dev.infusion.feature.vertical.model.WatchedDisplay =
        when (state?.status) {
            dev.infusion.core.model.watch.WatchStatus.IN_PROGRESS ->
                dev.infusion.feature.vertical.model.WatchedDisplay.InProgress(state.positionMs, state.completionFraction)
            dev.infusion.core.model.watch.WatchStatus.COMPLETED ->
                dev.infusion.feature.vertical.model.WatchedDisplay.Completed
            else -> dev.infusion.feature.vertical.model.WatchedDisplay.Unseen
        }

    companion object {

        const val MAX_HIERARCHY_ATTEMPTS = 2
    }
}
