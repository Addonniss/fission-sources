package dev.infusion.core.domain.watch

import dev.infusion.core.model.watch.WatchStatus

object SeriesContinuationDemand {

    fun nextSeasonToWalk(
        availableSeasons: Collection<Int>,
        watchStates: Map<Pair<Int, Int>, WatchStatus>,
        walkedSeasons: Map<Int, List<Int>>,
    ): Int? {
        val available = availableSeasons.filter { it > 0 }.distinct().sorted()
        if (available.isEmpty()) return null
        val availableSet = available.toSet()

        val inProgressSeasons = watchStates
            .filterValues { it == WatchStatus.IN_PROGRESS }
            .keys
            .map { it.first }
            .filter { it in availableSet }
            .distinct()
            .sorted()
        for (season in inProgressSeasons) {
            val episodes = walkedSeasons[season] ?: return season
            if (episodes.any { watchStates[season to it] == WatchStatus.IN_PROGRESS }) return null
        }

        val completedSeasons = watchStates
            .filterValues { it == WatchStatus.COMPLETED }
            .keys
            .map { it.first }
            .filter { it in availableSet }
            .distinct()
            .sortedDescending()

        var latestCompletedCandidate: Int? = null
        for (season in completedSeasons) {
            val episodes = walkedSeasons[season] ?: return season
            if (episodes.any { watchStates[season to it] == WatchStatus.COMPLETED }) {
                latestCompletedCandidate = season
                break
            }
        }
        val latestCompletedSeason = latestCompletedCandidate

            ?: return firstAvailableSeasonToWalk(available, walkedSeasons)

        val latestSeasonEpisodes = walkedSeasons.getValue(latestCompletedSeason)
        val latestCompletedEpisode = latestSeasonEpisodes
            .filter { watchStates[latestCompletedSeason to it] == WatchStatus.COMPLETED }
            .maxOrNull()
            ?: return firstAvailableSeasonToWalk(available, walkedSeasons)

        if (latestSeasonEpisodes.any {
                it > latestCompletedEpisode &&
                    watchStates[latestCompletedSeason to it] != WatchStatus.COMPLETED
            }
        ) {
            return null
        }
        for (index in available.indexOf(latestCompletedSeason) + 1 until available.size) {
            val season = available[index]
            val episodes = walkedSeasons[season] ?: return season
            if (episodes.any { watchStates[season to it] != WatchStatus.COMPLETED }) return null
        }

        return firstAvailableSeasonToWalk(available, walkedSeasons)
    }

    private fun firstAvailableSeasonToWalk(
        available: List<Int>,
        walkedSeasons: Map<Int, List<Int>>,
    ): Int? {
        for (season in available) {
            val episodes = walkedSeasons[season] ?: return season
            if (episodes.isNotEmpty()) return null
        }
        return null
    }
}
