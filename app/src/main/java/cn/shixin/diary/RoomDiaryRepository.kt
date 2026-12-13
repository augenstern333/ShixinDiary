package cn.shixin.diary

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.room.withTransaction
import java.io.File
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray

internal class RoomDiaryRepository(
    private val database: DiaryDatabase,
    private val files: DiaryImages
) {
    private val dao = database.dao()
    val emotions = EmotionStore(database)
    val partnerChat = ChatStore(database)
    private val writes = Mutex()
    val entries = dao.diaries().map { rows -> rows.map(DiaryRecord::toEntry) }
    val drafts = dao.drafts().map { rows -> rows.map(DraftRecord::toDraft) }

    fun search(query: String): Flow<List<Entry>> {
        val needle = query.trim()
        if (needle.isEmpty()) return entries
        val escaped = needle.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        return dao.search("%$escaped%").map { rows -> rows.map(DiaryRecord::toEntry) }
    }

    suspend fun quick(): Draft? = dao.quick()?.toDraft()

    suspend fun updateQuick(body: String) {
        writes.withLock { database.withTransaction { writeQuick(body) } }
    }

    suspend fun removeQuick() = writes.withLock {
        database.withTransaction { dao.quick()?.let { dao.deleteDraft(it.row.id) } }
    }

    suspend fun moveQuickToEditor(): Draft? = writes.withLock {
        database.withTransaction {
            val quick = dao.quick() ?: return@withTransaction null
            val moved = quick.row.copy(source = DraftSource.FULL_EDITOR.name, quickSlot = null)
            dao.putDraft(moved)
            quick.copy(row = moved).toDraft()
        }
    }

    suspend fun publishQuick(body: String): Entry? = mutate {
        if (body.isBlank()) return@mutate null
        writeQuick(body)?.let { publishStored(it.id) }
    }

    suspend fun saveDraft(draft: Draft) = mutate { writeDraft(draft) }

    // 把相册照片复制成应用私有附件，再保存草稿和附件关联。
    suspend fun addPhotos(draft: Draft, selected: List<Uri>): Draft {
        return writes.withLock {
            val images = draft.input.images.toMutableList()
            try {
                for (uri in selected.distinct()) {
                    if (images.size >= 6) break
                    val photo = files.copy(uri)
                    if (photo.file !in images) images.add(photo.file)
                }
                val composed = draft.copy(input = draft.input.copy(images = images.toList()))
                database.withTransaction { writeDraft(composed) }
                composed
            } finally {
                prune()
            }
        }
    }

    suspend fun publish(id: String): Entry? = mutate { publishStored(id) }
    suspend fun deleteEntry(id: String) = mutate { dao.deleteDiary(id) }
    suspend fun deleteDraft(id: String) = mutate { dao.deleteDraft(id) }
    suspend fun recoverImageCleanup() = writes.withLock { prune() }

    suspend fun exportBackup(output: java.io.OutputStream) = writes.withLock {
        val snapshot = database.withTransaction {
            dao.allDiaries().map { BackupDiary(it.toEntry(), it.row.createdAt, it.row.updatedAt, it.row.zoneId) } to
                (dao.allDrafts().map(DraftRecord::toDraft) + listOfNotNull(quick()))
        }
        withContext(Dispatchers.IO) { DiaryBackup.write(output, snapshot.first, snapshot.second, files::backupFile) }
    }

    suspend fun importBackup(preview: BackupPreview): BackupImportResult = writes.withLock {
        try {
            preview.imageNames.forEach { files.restore(File(preview.directory, it), it) }
            database.withTransaction {
                var importedDiaries = 0
                var importedDrafts = 0
                var skipped = 0
                for (item in preview.diaries) {
                    val entry = item.entry
                    if (dao.diary(entry.id) != null) { skipped++; continue }
                    dao.putDiary(DiaryRow(entry.id, entry.title.ifBlank { null }, entry.body,
                        entry.contentVersion, entry.contentHash, entry.mood?.name, entry.date.toString(),
                        item.zoneId, item.createdAt, item.updatedAt))
                    dao.putMedia(mediaFor(entry.images, diaryId = entry.id))
                    dao.putTags(entry.tags.map { TagRow(UUID.randomUUID().toString(), it, createdAt = item.createdAt) })
                    dao.linkTags(dao.tags(entry.tags).map { DiaryTagRow(entry.id, it.id) })
                    importedDiaries++
                }
                for (draft in preview.drafts) {
                    if (dao.draft(draft.id) != null) { skipped++; continue }
                    writeDraft(draft)
                    importedDrafts++
                }
                BackupImportResult(importedDiaries, importedDrafts, skipped)
            }
        } finally {
            prune()
        }
    }

    private suspend fun writeQuick(body: String): Draft? {
        val existing = dao.quick()
        if (body.isBlank()) {
            existing?.let { dao.deleteDraft(it.row.id) }
            return null
        }
        val draft = existing?.toDraft()?.copy(input = EntryInput(body = body))
            ?: Draft.new(EntryInput(body = body), source = DraftSource.HOME_QUICK)
        writeDraft(draft)
        return draft
    }

    private suspend fun writeDraft(draft: Draft) {
        if (!draft.input.hasContent && draft.source == DraftSource.FULL_EDITOR) {
            dao.deleteDraft(draft.id)
            return
        }
        val assets = mediaFor(draft.input.images, draftId = draft.id)
        dao.putDraft(draft.toRow())
        dao.clearDraftMedia(draft.id)
        dao.putMedia(assets)
    }

    // 在发布事务中写入正式日记，并将草稿的图片和标签关联到日记。
    private suspend fun publishStored(draftId: String): Entry? {
        val draft = dao.draft(draftId) ?: return null
        val body = draft.row.body.trim()
        if (body.isEmpty()) return null
        val previous = draft.row.entryId?.let { dao.diary(it)?.row ?: return null }
        val now = System.currentTimeMillis()
        val row = DiaryRow(
            previous?.id ?: UUID.randomUUID().toString(), draft.row.title?.trim()?.ifBlank { null }, body,
            (previous?.contentVersion ?: 0) + if (previous == null || previous.body != body) 1 else 0,
            MessageDigest.getInstance("SHA-256").digest(body.toByteArray(Charsets.UTF_8)).toHex(),
            draft.row.mood, previous?.date ?: draft.row.date, if (previous != null) previous.zoneId else draft.row.zoneId,
            previous?.createdAt ?: now, now
        )
        val assets = mediaFor(draft.images.orderedPaths(), diaryId = row.id)
        val names = decodeTags(draft.row.tags).map(String::trim).filter(String::isNotEmpty).distinct()
        dao.putDiary(row)
        emotions.onPublished(row, previous?.body != body)
        dao.clearDiaryMedia(row.id)
        dao.putMedia(assets)
        dao.clearTags(row.id)
        dao.putTags(names.map { TagRow(UUID.randomUUID().toString(), it, createdAt = now) })
        dao.linkTags(dao.tags(names).map { DiaryTagRow(row.id, it.id) })
        dao.deleteDraft(draftId)
        return checkNotNull(dao.diary(row.id)).toEntry()
    }

    private suspend fun mediaFor(input: List<String>, diaryId: String? = null, draftId: String? = null): List<MediaRow> {
        if (input.isEmpty()) return emptyList()
        val paths = input.distinct()
        val known = dao.imageMetadata(paths).associateBy(MediaRow::localPath)
        return paths.mapIndexed { order, path ->
            val id = UUID.randomUUID().toString()
            known[path]?.copy(id = id, diaryId = diaryId, draftId = draftId, sortOrder = order)
                ?: files.info(path).let { meta ->
                    MediaRow(id, diaryId, draftId, path, meta.mimeType, meta.width, meta.height, order, System.currentTimeMillis())
                }
        }
    }

    private suspend fun <T> mutate(action: suspend () -> T): T = writes.withLock {
        val result = database.withTransaction { action() }
        prune()
        result
    }

    private suspend fun prune() {
        files.clean(dao.fileReferences().toSet())
    }

    companion object {
        private val instances = mutableMapOf<String, RoomDiaryRepository>()

        @Synchronized fun get(context: Context, storageKey: String = ""): RoomDiaryRepository = instances.getOrPut(storageKey) {
            val app = context.applicationContext
            val db = Room.databaseBuilder(app, DiaryDatabase::class.java, accountStorageName("shixin-journal.db", storageKey))
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4).build()
            RoomDiaryRepository(db, DiaryImages(app.contentResolver, diaryImageDirectory(app, storageKey)))
        }
    }
}

private fun Draft.toRow() = DraftRow(
    id, source.name, if (source == DraftSource.HOME_QUICK) 1 else null, entryId, input.title.ifBlank { null },
    input.body, input.mood?.name, JSONArray(input.tags).toString(), date.toString(), zoneId,
    createdAt, System.currentTimeMillis()
)

private fun DraftRecord.toDraft() = Draft(
    row.id, EntryInput(row.title.orEmpty(), row.body, mood(row.mood), decodeTags(row.tags), images.orderedPaths()),
    DraftSource.valueOf(row.source), row.entryId, LocalDate.parse(row.date), row.zoneId, row.createdAt
)

private fun DiaryRecord.toEntry() = Entry(
    row.id, row.title.orEmpty(), row.body, LocalDate.parse(row.date), mood(row.mood),
    tags.map(TagRow::name).sorted(), images.orderedPaths(), row.contentVersion, row.contentHash
)

private fun mood(value: String?): Mood? = Mood.entries.firstOrNull { it.name == value }
private fun List<MediaRow>.orderedPaths() = sortedBy(MediaRow::sortOrder).map(MediaRow::localPath)

private fun decodeTags(value: String): List<String> {
    val array = JSONArray(value)
    return List(array.length()) { array.getString(it) }
}
