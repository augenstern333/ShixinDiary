package cn.shixin.diary

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AccountStoreTest {
    @Test
    fun registrationAndLogoutPersistAcrossDatabaseReopens() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "account-test-${UUID.randomUUID()}.db"
        try {
            val first = withDatabase(context, name) { db ->
                val store = AccountStore(db)
                assertFalse(store.hasAccounts())
                assertNull(store.active())
                assertTrue(runCatching { store.register("First", "test-pass-123", "different") }.exceptionOrNull() is AccountInputError)
                assertFalse(store.hasAccounts())
                store.register("First", "test-pass-123", "test-pass-123").also {
                    assertEquals("", it.storageKey)
                    assertEquals(it, store.active())
                }
            }
            withDatabase(context, name) { db ->
                val store = AccountStore(db)
                assertEquals(first, store.active())
                store.logout(first)
            }
            withDatabase(context, name) { db ->
                val store = AccountStore(db)
                assertNull(store.active())
                assertTrue(runCatching { store.login("FIRST", "wrong-password") }.exceptionOrNull() is AccountInputError)
                assertNull(store.active())
                assertTrue(runCatching {
                    store.register(" first ", "test-pass-123", "test-pass-123")
                }.exceptionOrNull() is AccountInputError)
                val second = store.register("Second", "test-pass-123", "test-pass-123")
                assertNotEquals(first.storageKey, second.storageKey)
                assertNotEquals(diaryImageDirectory(context, first.storageKey), diaryImageDirectory(context, second.storageKey))
                val a = checkNotNull(db.accounts().find("first"))
                val b = checkNotNull(db.accounts().find("second"))
                assertFalse(a.salt.contentEquals(b.salt))
                assertFalse(a.passwordHash.contentEquals(b.passwordHash))
                store.logout(second)
                assertEquals(first, store.login(" FIRST ", "test-pass-123"))
                assertEquals(first, store.active())
            }
        } finally {
            context.deleteDatabase(name)
        }
        Unit
    }

    private suspend fun <T> withDatabase(context: Context, name: String, block: suspend (AccountDatabase) -> T): T {
        val database = Room.databaseBuilder(context, AccountDatabase::class.java, name).build()
        try {
            return block(database)
        } finally {
            database.close()
        }
    }
}
