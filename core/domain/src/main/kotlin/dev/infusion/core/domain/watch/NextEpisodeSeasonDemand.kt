package dev.infusion.core.domain.watch

object NextEpisodeSeasonDemand {

    fun nextSeasonToResolve(
        completedSeason: Int,
        completedEpisode: Int,
        resolvedSeasons: Map<Int, Set<Int>>,
    ): Int? {

        val completedSeasonEpisodes = resolvedSeasons[completedSeason]
            ?: return completedSeason
        if (completedEpisode + 1 in completedSeasonEpisodes) return null

        val followingSeason = completedSeason + 1
        if (followingSeason in resolvedSeasons) return null
        return followingSeason
    }
}
