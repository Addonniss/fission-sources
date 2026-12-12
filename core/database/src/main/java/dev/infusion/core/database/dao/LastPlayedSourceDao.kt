package dev.infusion.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import dev.infusion.core.database.entity.LastPlayedSourceEntity

@Dao
interface LastPlayedSourceDao {

    @Query(
        """
        INSERT INTO last_played_sources (
            profile_id, unit_key, canonical_title_id, source_id, native_item_id, family_id,
            candidate_id, provider_name, original_label, provider_description, resolution,
            size_bytes, entry_evidence, committed_at_ms, commit_order
        ) VALUES (
            :profileId, :unitKey, :canonicalTitleId, :sourceId, :nativeItemId, :familyId,
            :candidateId, :providerName, :originalLabel, :providerDescription, :resolution,
            :sizeBytes, :entryEvidence, :committedAtMs, :commitOrder
        )
        ON CONFLICT(profile_id, unit_key) DO UPDATE SET
            canonical_title_id = excluded.canonical_title_id,
            source_id = excluded.source_id,
            native_item_id = excluded.native_item_id,
            family_id = excluded.family_id,
            candidate_id = excluded.candidate_id,
            provider_name = excluded.provider_name,
            original_label = excluded.original_label,
            provider_description = excluded.provider_description,
            resolution = excluded.resolution,
            size_bytes = excluded.size_bytes,
            entry_evidence = excluded.entry_evidence,
            committed_at_ms = excluded.committed_at_ms,
            commit_order = excluded.commit_order
        WHERE excluded.commit_order > last_played_sources.commit_order
           OR (
               excluded.commit_order = last_played_sources.commit_order
               AND excluded.committed_at_ms >= last_played_sources.committed_at_ms
           )
        """,
    )
    fun upsertIfNewer(
        profileId: String,
        unitKey: String,
        canonicalTitleId: String,
        sourceId: String,
        nativeItemId: String,
        familyId: String,
        candidateId: String?,
        providerName: String,
        originalLabel: String,
        providerDescription: String?,
        resolution: String?,
        sizeBytes: Long?,
        entryEvidence: String?,
        committedAtMs: Long,
        commitOrder: Long,
    )

    @Transaction
    fun recordIfEligible(
        profileId: String,
        unitKey: String,
        canonicalTitleId: String,
        sourceId: String,
        nativeItemId: String,
        familyId: String,
        candidateId: String?,
        providerName: String,
        originalLabel: String,
        providerDescription: String?,
        resolution: String?,
        sizeBytes: Long?,
        entryEvidence: String?,
        committedAtMs: Long,
        commitOrder: Long,
    ): Boolean {
        if (!profileExists(profileId)) return false
        if (!activeSourceExists(sourceId)) return false
        upsertIfNewer(
            profileId = profileId,
            unitKey = unitKey,
            canonicalTitleId = canonicalTitleId,
            sourceId = sourceId,
            nativeItemId = nativeItemId,
            familyId = familyId,
            candidateId = candidateId,
            providerName = providerName,
            originalLabel = originalLabel,
            providerDescription = providerDescription,
            resolution = resolution,
            sizeBytes = sizeBytes,
            entryEvidence = entryEvidence,
            committedAtMs = committedAtMs,
            commitOrder = commitOrder,
        )
        return lastWriteChanged() > 0
    }

    @Query(
        "SELECT * FROM last_played_sources WHERE profile_id = :profileId AND unit_key = :unitKey LIMIT 1",
    )
    fun get(profileId: String, unitKey: String): LastPlayedSourceEntity?

    @Query("SELECT * FROM last_played_sources WHERE canonical_title_id = :titleId")
    fun listByTitle(titleId: String): List<LastPlayedSourceEntity>

    @Query("DELETE FROM last_played_sources WHERE source_id = :sourceId")
    fun deleteBySource(sourceId: String): Int

    @Query("DELETE FROM last_played_sources WHERE profile_id = :profileId")
    fun deleteByProfile(profileId: String): Int

    @Query("DELETE FROM last_played_sources WHERE profile_id = :profileId AND unit_key = :unitKey")
    fun deleteOne(profileId: String, unitKey: String): Int

    @Query(
        """
        UPDATE last_played_sources
        SET unit_key = :newUnitKey, canonical_title_id = :survivorTitleId
        WHERE profile_id = :profileId AND unit_key = :oldUnitKey
        """,
    )
    fun rekey(profileId: String, oldUnitKey: String, newUnitKey: String, survivorTitleId: String): Int

    @Query("SELECT EXISTS(SELECT 1 FROM profiles WHERE profile_id = :profileId)")
    fun profileExists(profileId: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM sources WHERE source_id = :sourceId AND removed_at_ms IS NULL)")
    fun activeSourceExists(sourceId: String): Boolean

    @Query("SELECT changes()")
    fun lastWriteChanged(): Int

    @Transaction
    fun reconcileTitle(loserTitleId: String, survivorTitleId: String) {
        if (loserTitleId == survivorTitleId) return
        for (row in listByTitle(loserTitleId)) {
            val newUnitKey = rekeyedUnitKey(row.unitKey, loserTitleId, survivorTitleId) ?: continue
            if (newUnitKey == row.unitKey) continue
            val existing = get(row.profileId, newUnitKey)
            when {
                existing == null ->
                    rekey(row.profileId, row.unitKey, newUnitKey, survivorTitleId)

                existing.commitOrder >= row.commitOrder ->

                    deleteOne(row.profileId, row.unitKey)

                else -> {
                    deleteOne(row.profileId, newUnitKey)
                    rekey(row.profileId, row.unitKey, newUnitKey, survivorTitleId)
                }
            }
        }
    }
}

private fun rekeyedUnitKey(oldUnitKey: String, loserTitleId: String, survivorTitleId: String): String? =
    when {
        oldUnitKey == loserTitleId -> survivorTitleId
        oldUnitKey.startsWith("S:$loserTitleId:") ->
            "S:$survivorTitleId:" + oldUnitKey.removePrefix("S:$loserTitleId:")
        else -> null
    }
