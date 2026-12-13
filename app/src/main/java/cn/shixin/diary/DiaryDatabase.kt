package cn.shixin.diary

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.Junction
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Relation
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "diaries")
internal data class DiaryRow(
    @PrimaryKey val id: String,
    val title: String?,
    val body: String,
    @ColumnInfo(name = "content_version") val contentVersion: Long,
    @ColumnInfo(name = "content_hash") val contentHash: String,
    @ColumnInfo(name = "self_mood") val mood: String?,
    @ColumnInfo(name = "entry_local_date") val date: String,
    @ColumnInfo(name = "zone_id") val zoneId: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

@Entity(
    tableName = "diary_drafts",
    foreignKeys = [ForeignKey(
        entity = DiaryRow::class, parentColumns = ["id"], childColumns = ["target_diary_id"], onDelete = ForeignKey.CASCADE
    )],
    indices = [Index("target_diary_id"), Index(value = ["quick_slot"], unique = true)]
)
internal data class DraftRow(
    @PrimaryKey val id: String,
    val source: String,
    @ColumnInfo(name = "quick_slot") val quickSlot: Int?,
    @ColumnInfo(name = "target_diary_id") val entryId: String?,
    val title: String?,
    val body: String,
    @ColumnInfo(name = "self_mood") val mood: String?,
    @ColumnInfo(name = "draft_tags_json") val tags: String,
    @ColumnInfo(name = "entry_local_date") val date: String,
    @ColumnInfo(name = "zone_id") val zoneId: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

@Entity(
    tableName = "media_assets",
    foreignKeys = [
        ForeignKey(entity = DiaryRow::class, parentColumns = ["id"], childColumns = ["diary_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = DraftRow::class, parentColumns = ["id"], childColumns = ["draft_id"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index("diary_id"), Index("draft_id"), Index("local_path")]
)
internal data class MediaRow(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "diary_id") val diaryId: String?,
    @ColumnInfo(name = "draft_id") val draftId: String?,
    @ColumnInfo(name = "local_path") val localPath: String,
    @ColumnInfo(name = "mime_type") val mimeType: String,
    val width: Int,
    val height: Int,
    @ColumnInfo(name = "sort_order") val sortOrder: Int,
    @ColumnInfo(name = "created_at") val createdAt: Long
) {
    init {
        require((diaryId == null) != (draftId == null))
    }
}

@Entity(tableName = "tags", indices = [Index(value = ["name"], unique = true)])
internal data class TagRow(
    @PrimaryKey val id: String,
    val name: String,
    val color: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long
)

@Entity(
    tableName = "diary_tags",
    primaryKeys = ["diary_id", "tag_id"],
    foreignKeys = [
        ForeignKey(entity = DiaryRow::class, parentColumns = ["id"], childColumns = ["diary_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = TagRow::class, parentColumns = ["id"], childColumns = ["tag_id"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index("tag_id")]
)
internal data class DiaryTagRow(
    @ColumnInfo(name = "diary_id") val diaryId: String,
    @ColumnInfo(name = "tag_id") val tagId: String
)

internal data class DiaryRecord(
    @Embedded val row: DiaryRow,
    @Relation(parentColumn = "id", entityColumn = "diary_id") val images: List<MediaRow>,
    @Relation(parentColumn = "id", entityColumn = "id", associateBy = Junction(
        value = DiaryTagRow::class, parentColumn = "diary_id", entityColumn = "tag_id"
    )) val tags: List<TagRow>
)

internal data class DraftRecord(
    @Embedded val row: DraftRow,
    @Relation(parentColumn = "id", entityColumn = "draft_id") val images: List<MediaRow>
)

@Dao
internal interface DiaryDao {
    @Transaction
    @Query("SELECT * FROM diaries ORDER BY created_at DESC, id")
    fun diaries(): Flow<List<DiaryRecord>>

    @Transaction
    @Query("SELECT * FROM diaries ORDER BY created_at DESC, id")
    suspend fun allDiaries(): List<DiaryRecord>

    @Transaction
    @Query("""
        SELECT * FROM diaries
        WHERE title LIKE :pattern ESCAPE '\' OR body LIKE :pattern ESCAPE '\'
        ORDER BY created_at DESC, id
    """)
    fun search(pattern: String): Flow<List<DiaryRecord>>

    @Transaction
    @Query("SELECT * FROM diary_drafts WHERE quick_slot IS NULL ORDER BY updated_at DESC, id")
    fun drafts(): Flow<List<DraftRecord>>

    @Transaction
    @Query("SELECT * FROM diary_drafts WHERE quick_slot IS NULL ORDER BY updated_at DESC, id")
    suspend fun allDrafts(): List<DraftRecord>

    @Transaction
    @Query("SELECT * FROM diary_drafts WHERE quick_slot = 1")
    suspend fun quick(): DraftRecord?

    @Transaction
    @Query("SELECT * FROM diary_drafts WHERE id = :id")
    suspend fun draft(id: String): DraftRecord?

    @Transaction
    @Query("SELECT * FROM diaries WHERE id = :id")
    suspend fun diary(id: String): DiaryRecord?

    @Query("""
        SELECT * FROM diaries WHERE entry_local_date BETWEEN :from AND :through AND TRIM(body) != ''
        ORDER BY entry_local_date DESC, created_at DESC, id LIMIT 3
    """)
    suspend fun recentPartnerDiaries(from: String, through: String): List<DiaryRow>

    @Upsert suspend fun putDiary(row: DiaryRow)
    @Upsert suspend fun putDraft(row: DraftRow)

    @Query("DELETE FROM diaries WHERE id = :id") suspend fun deleteDiary(id: String)
    @Query("DELETE FROM diary_drafts WHERE id = :id") suspend fun deleteDraft(id: String)

    @Query("SELECT * FROM media_assets WHERE local_path IN (:paths)")
    suspend fun imageMetadata(paths: List<String>): List<MediaRow>

    @Query("SELECT DISTINCT local_path FROM media_assets") suspend fun fileReferences(): List<String>
    @Query("DELETE FROM media_assets WHERE diary_id = :id") suspend fun clearDiaryMedia(id: String)
    @Query("DELETE FROM media_assets WHERE draft_id = :id") suspend fun clearDraftMedia(id: String)
    @Insert suspend fun putMedia(images: List<MediaRow>)

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun putTags(tags: List<TagRow>)
    @Query("SELECT * FROM tags WHERE name IN (:names)") suspend fun tags(names: List<String>): List<TagRow>
    @Query("DELETE FROM diary_tags WHERE diary_id = :diaryId") suspend fun clearTags(diaryId: String)
    @Insert suspend fun linkTags(tags: List<DiaryTagRow>)
}

@Database(
    entities = [DiaryRow::class, DraftRow::class, MediaRow::class, TagRow::class, DiaryTagRow::class,
        OnlineConsent::class, EmotionTask::class, EmotionResult::class, EmotionCorrection::class, ChatTurn::class],
    version = 4,
    exportSchema = true
)
// Room 管理手机本地 SQLite。diaries 保存正式日记，diary_drafts 保存草稿，media_assets 保存图片文件引用。真机和模拟器数据各自独立。
internal abstract class DiaryDatabase : RoomDatabase() {
    abstract fun dao(): DiaryDao
    abstract fun emotionDao(): EmotionDao
    abstract fun chatDao(): ChatDao
}
