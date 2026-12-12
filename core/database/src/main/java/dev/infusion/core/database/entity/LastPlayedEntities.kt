package dev.infusion.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

@Entity(
    tableName = "last_played_sources",
    primaryKeys = ["profile_id", "unit_key"],
    foreignKeys = [
        ForeignKey(
            entity = ProfileEntity::class,
            parentColumns = ["profile_id"],
            childColumns = ["profile_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = SourceEntity::class,
            parentColumns = ["source_id"],
            childColumns = ["source_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [

        Index(value = ["source_id"]),

        Index(value = ["canonical_title_id"]),
    ],
)
data class LastPlayedSourceEntity(
    @ColumnInfo(name = "profile_id") val profileId: String,
    @ColumnInfo(name = "unit_key") val unitKey: String,
    @ColumnInfo(name = "canonical_title_id") val canonicalTitleId: String,
    @ColumnInfo(name = "source_id") val sourceId: String,
    @ColumnInfo(name = "native_item_id") val nativeItemId: String,
    @ColumnInfo(name = "family_id") val familyId: String,
    @ColumnInfo(name = "candidate_id") val candidateId: String?,
    @ColumnInfo(name = "provider_name") val providerName: String,
    @ColumnInfo(name = "original_label") val originalLabel: String,
    @ColumnInfo(name = "provider_description") val providerDescription: String?,
    @ColumnInfo(name = "resolution") val resolution: String?,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long?,

    @ColumnInfo(name = "entry_evidence") val entryEvidence: String? = null,
    @ColumnInfo(name = "committed_at_ms") val committedAtMs: Long,
    @ColumnInfo(name = "commit_order") val commitOrder: Long,
)
