package cn.shixin.diary

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalDiaryTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun quickDraftMovesOnceAndSurvivesReopen() = runBlocking<Unit> {
        withStorage { storage, _ ->
            val moved = storage.open { repo ->
                repo.updateQuick("清空测试")
                repo.updateQuick(" ")
                assertNull(repo.moveQuickToEditor())
                repo.updateQuick("初稿")
                val first = requireNotNull(repo.quick())
                repo.updateQuick("中文正文 100%")
                assertEquals(first.id, repo.quick()?.id)
                requireNotNull(repo.moveQuickToEditor()).also { assertEquals(first.id, it.id) }
            }
            val diary = storage.open { repo ->
                assertNull(repo.quick())
                assertEquals(listOf(moved), repo.drafts.first())
                assertTrue(repo.entries.first().isEmpty())
                val published = requireNotNull(repo.publish(moved.id))
                assertNull(repo.publish(moved.id))
                published
            }
            storage.open { repo ->
                assertEquals(listOf(diary), repo.search("中文").first())
                assertEquals(listOf(diary), repo.search("%").first())
                assertTrue(repo.search("_").first().isEmpty())
                assertTrue(repo.drafts.first().isEmpty())
                assertEquals("中文正文 100%", diary.body)
                assertEquals(1L, diary.contentVersion)
            }
        }
    }

    @Test
    fun photoOrderTagsVersionsAndSharedFileCleanup() = runBlocking<Unit> {
        withStorage { storage, dir ->
            val input = EntryInput("中文标题", "第一版", Mood.CALM, listOf("生活", "生活"))
            val first = File(dir, "first.png")
            val second = File(dir, "second.png")
            savePng(first, 4, 6)
            savePng(second, 6, 4)
            val original = storage.open { repo ->
                val draft = Draft.new(input)
                val withPhotos = repo.addPhotos(draft, listOf(Uri.fromFile(first), Uri.fromFile(second)))
                repo.saveDraft(withPhotos.copy(input = withPhotos.input.copy(images = withPhotos.input.images.reversed())))
                requireNotNull(repo.publish(draft.id))
            }
            first.delete()
            second.delete()
            storage.open { repo ->
                assertEquals(listOf(original), repo.search("中文标题").first())
                assertEquals(2, original.images.size)
                assertEquals(listOf("生活"), original.tags)
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(File(dir, "images/${original.images.first()}").path, bounds)
                assertEquals(6, bounds.outWidth)
                val editor = Draft.new(original.toInput().copy(tags = listOf("旅行")), original)
                repo.saveDraft(editor)
                val sameBody = requireNotNull(repo.publish(editor.id))
                assertEquals(original.contentVersion, sameBody.contentVersion)
                assertEquals(original.contentHash, sameBody.contentHash)
                assertEquals(listOf("旅行"), sameBody.tags)
                val changed = Draft.new(sameBody.toInput().copy(body = "第二版"), sameBody)
                repo.saveDraft(changed)
                val updated = requireNotNull(repo.publish(changed.id))
                assertEquals(2L, updated.contentVersion)
                assertNotEquals(original.contentHash, updated.contentHash)
                assertEquals(original.date, updated.date)
                assertTrue(repo.search("第一版").first().isEmpty())
                assertTrue(original.images.all { File(dir, "images/$it").isFile })
                repo.deleteEntry(updated.id)
                assertTrue(repo.entries.first().isEmpty())
                assertTrue(original.images.none { File(dir, "images/$it").exists() })
            }
        }
    }

    private fun savePng(file: File, width: Int, height: Int) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    private inner class Storage(val name: String, val directory: File) {
        suspend fun <T> open(block: suspend (RoomDiaryRepository) -> T): T {
            val db = Room.databaseBuilder(context, DiaryDatabase::class.java, name).build()
            try {
                return block(RoomDiaryRepository(db, DiaryImages(context.contentResolver, File(directory, "images"))))
            } finally {
                db.close()
            }
        }
    }

    private suspend fun withStorage(test: suspend (Storage, File) -> Unit) {
        val name = "m1-" + UUID.randomUUID()
        val directory = File(context.cacheDir, name).apply { mkdir() }
        try {
            test(Storage(name, directory), directory)
        } finally {
            context.deleteDatabase(name)
            directory.deleteRecursively()
        }
    }
}
