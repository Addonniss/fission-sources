package dev.infusion.core.database.store

import dev.infusion.core.database.Clock
import dev.infusion.core.database.dao.LastPlayedSourceDao
import dev.infusion.core.database.entity.LastPlayedSourceEntity
import dev.infusion.core.domain.candidate.SourceEntryFingerprint
import dev.infusion.core.domain.catalog.LastPlayedSource
import dev.infusion.core.domain.catalog.LastPlayedSourceStore
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class RoomLastPlayedSourceStore(
    private val dao: LastPlayedSourceDao,
    private val clock: Clock = Clock.SYSTEM,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : LastPlayedSourceStore {

    private val lastCommitOrder = AtomicLong(0L)

    private val writeMutex = Mutex()

    override suspend fun record(
        profileId: String,
        unitKey: String,
        source: LastPlayedSource,
    ): Boolean = withContext(ioDispatcher) {
        val wallMs = clock.nowMs()
        val commitOrder = nextCommitOrder(wallMs)
        writeMutex.withLock {
            try {
                dao.recordIfEligible(
                    profileId = profileId,
                    unitKey = unitKey,
                    canonicalTitleId = source.canonicalTitleId,
                    sourceId = source.sourceId,
                    nativeItemId = source.nativeItemId,
                    familyId = source.familyId,
                    candidateId = source.candidateId,
                    providerName = source.providerName,
                    originalLabel = source.originalLabel,
                    providerDescription = source.providerDescription,
                    resolution = source.resolution,
                    sizeBytes = source.sizeBytes,

                    entryEvidence = SourceEntryFingerprint.encode(source.entryEvidence),
                    committedAtMs = wallMs,
                    commitOrder = commitOrder,
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Throwable) {

                false
            }
        }
    }

    override suspend fun find(profileId: String, unitKey: String): LastPlayedSource? =
        withContext(ioDispatcher) {
            dao.get(profileId, unitKey)?.toDomain()
        }

    override suspend fun clearForSource(sourceId: String): Int = withContext(ioDispatcher) {
        dao.deleteBySource(sourceId)
    }

    override suspend fun clearForProfile(profileId: String): Int = withContext(ioDispatcher) {
        dao.deleteByProfile(profileId)
    }

    private fun nextCommitOrder(wallMs: Long): Long {
        while (true) {
            val previous = lastCommitOrder.get()
            val next = if (wallMs > previous) wallMs else previous + 1
            if (lastCommitOrder.compareAndSet(previous, next)) return next
        }
    }
}

private fun LastPlayedSourceEntity.toDomain(): LastPlayedSource = LastPlayedSource(
    sourceId = sourceId,
    canonicalTitleId = canonicalTitleId,
    nativeItemId = nativeItemId,
    familyId = familyId,
    candidateId = candidateId,
    providerName = providerName,
    originalLabel = originalLabel,
    providerDescription = providerDescription,
    resolution = resolution,
    sizeBytes = sizeBytes,

    entryEvidence = SourceEntryFingerprint.decode(entryEvidence),
)
