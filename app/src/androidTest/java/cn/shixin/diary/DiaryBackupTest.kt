package cn.shixin.diary

import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DiaryBackupTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun roundTripIncludesPhotosAndDraftsAndSkipsExistingRecords() = runBlocking<Unit> {
        val root = File(context.cacheDir, "backup-test-${UUID.randomUUID()}").apply { mkdirs() }
        val databases = List(2) { Room.inMemoryDatabaseBuilder(context, DiaryDatabase::class.java).build() }
        try {
            val source = RoomDiaryRepository(databases[0], DiaryImages(context.contentResolver, File(root, "source")))
            val targetImages = File(root, "target")
            val target = RoomDiaryRepository(databases[1], DiaryImages(context.contentResolver, targetImages))
            val png = File(root, "photo.png")
            val bitmap = Bitmap.createBitmap(3, 4, Bitmap.Config.ARGB_8888)
            png.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            val draft = source.addPhotos(Draft.new(EntryInput("测试标题", "备份正文", Mood.CALM, listOf("生活"))), listOf(Uri.fromFile(png)))
            val original = requireNotNull(source.publish(draft.id))
            source.updateQuick("还未完成的草稿")
            val output = ByteArrayOutputStream()
            source.exportBackup(output)
            val preview = DiaryBackup.read(ByteArrayInputStream(output.toByteArray()), root)
            try {
                val imported = target.importBackup(preview)
                assertEquals(1, imported.diaries)
                assertEquals(1, imported.drafts)
                assertEquals(original, target.entries.first().single())
                assertEquals("还未完成的草稿", target.drafts.first().single().input.body)
                assertTrue(File(targetImages, original.images.single()).isFile)
                val edited = Draft.new(original.toInput().copy(body = "手机已有的新正文"), original)
                target.saveDraft(edited)
                target.publish(edited.id)
                val duplicate = target.importBackup(preview)
                assertEquals(0, duplicate.diaries)
                assertEquals(2, duplicate.skipped)
                assertEquals("手机已有的新正文", target.entries.first().single().body)
                assertTrue(databases[1].emotionDao().active().isEmpty())
            } finally { preview.discard() }
        } finally {
            databases.forEach { it.close() }
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsTraversalAndCorruptPhotosBeforeRestore() {
        val root = File(context.cacheDir, "backup-invalid-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            for (name in listOf("../escape", "images/" + "a".repeat(64))) {
                val bytes = ByteArrayOutputStream()
                ZipOutputStream(bytes).use { zip ->
                    zip.putNextEntry(ZipEntry(name)); zip.write("invalid".toByteArray()); zip.closeEntry()
                }
                try {
                    DiaryBackup.read(ByteArrayInputStream(bytes.toByteArray()), root)
                    fail("Invalid archive was accepted")
                } catch (error: Exception) {
                    assertTrue(error is IllegalArgumentException || error is java.io.IOException)
                }
                assertTrue(root.listFiles().orEmpty().isEmpty())
            }
        } finally { root.deleteRecursively() }
    }
}
