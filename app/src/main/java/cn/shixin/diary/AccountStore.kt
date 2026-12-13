package cn.shixin.diary

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.withTransaction
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class AccountProfile(val storageKey: String, val username: String)

@Entity(tableName = "local_accounts", indices = [Index(value = ["loginName"], unique = true)])
internal data class LocalAccount(
    @PrimaryKey val storageKey: String,
    val username: String,
    val loginName: String,
    val salt: ByteArray,
    val passwordHash: ByteArray,
    val iterations: Int
) {
    fun profile() = AccountProfile(storageKey, username)
}

@Entity(
    tableName = "account_session",
    foreignKeys = [ForeignKey(
        entity = LocalAccount::class,
        parentColumns = ["storageKey"],
        childColumns = ["storageKey"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index("storageKey")]
)
internal data class AccountSession(@PrimaryKey val slot: Int = 0, val storageKey: String)

@Dao
internal interface AccountDao {
    @Query("SELECT EXISTS(SELECT 1 FROM local_accounts)")
    suspend fun hasAccounts(): Boolean

    @Query("SELECT * FROM local_accounts WHERE loginName = :name")
    suspend fun find(name: String): LocalAccount?

    @Query("""
        SELECT local_accounts.storageKey, username FROM local_accounts
        JOIN account_session USING (storageKey) WHERE account_session.slot = 0
    """)
    suspend fun active(): AccountProfile?

    @Insert suspend fun insert(account: LocalAccount)
    @Upsert suspend fun setSession(session: AccountSession)
    @Query("DELETE FROM account_session WHERE slot = 0 AND storageKey = :storageKey")
    suspend fun clearSession(storageKey: String)
}

@Database(entities = [LocalAccount::class, AccountSession::class], version = 1, exportSchema = true)
internal abstract class AccountDatabase : RoomDatabase() {
    abstract fun accounts(): AccountDao

    companion object {
        private var instance: AccountDatabase? = null

        @Synchronized fun get(context: Context): AccountDatabase = instance ?: Room.databaseBuilder(
            context.applicationContext, AccountDatabase::class.java, "shixin-accounts.db"
        ).build().also { instance = it }
    }
}

internal class AccountInputError(message: String) : IllegalArgumentException(message)

internal class AccountStore(private val database: AccountDatabase) {
    private val dao = database.accounts()

    suspend fun active() = dao.active()
    suspend fun hasAccounts() = dao.hasAccounts()

    suspend fun register(username: String, password: String, confirmation: String): AccountProfile {
        val name = username.trim()
        if (!usernamePattern.matches(name)) throw AccountInputError("用户名须为 3–32 个字符，可使用文字、数字、点、下划线或连字符。")
        if (password.length !in 8..128 || password.isBlank()) throw AccountInputError("密码须为 8–128 个字符。")
        if (password != confirmation) throw AccountInputError("两次输入的密码不一致。")
        val loginName = name.lowercase(Locale.ROOT)
        val salt = ByteArray(16).also(random::nextBytes)
        val hash = derive(password, salt, iterations)
        return database.withTransaction {
            if (dao.find(loginName) != null) throw AccountInputError("这个用户名已注册。")
            // The first account owns the existing diary and its original file paths.
            val storageKey = if (dao.hasAccounts()) UUID.randomUUID().toString() else ""
            val account = LocalAccount(storageKey, name, loginName, salt, hash, iterations)
            dao.insert(account)
            dao.setSession(AccountSession(storageKey = storageKey))
            account.profile()
        }
    }

    // 在手机本地查找账号并校验密码。账号对应的存储标识用于选择日记数据。
    suspend fun login(username: String, password: String): AccountProfile {
        val name = username.trim().lowercase(Locale.ROOT)
        if (!usernamePattern.matches(username.trim()) || password.length !in 1..128) {
            throw AccountInputError("用户名或密码不正确。")
        }
        val account = dao.find(name)
        val hash = derive(password, account?.salt ?: ByteArray(16), account?.iterations ?: iterations)
        if (account == null || !MessageDigest.isEqual(hash, account.passwordHash)) {
            throw AccountInputError("用户名或密码不正确。")
        }
        dao.setSession(AccountSession(storageKey = account.storageKey))
        return account.profile()
    }

    suspend fun logout(profile: AccountProfile) = dao.clearSession(profile.storageKey)

    private suspend fun derive(password: String, salt: ByteArray, rounds: Int) = withContext(Dispatchers.Default) {
        val chars = password.toCharArray()
        val spec = PBEKeySpec(chars, salt, rounds, 256)
        chars.fill('\u0000')
        try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private companion object {
        val usernamePattern = Regex("[\\p{L}\\p{N}._-]{3,32}")
        val random = SecureRandom()
        const val iterations = 600_000
    }
}

internal fun accountStorageName(base: String, storageKey: String) =
    if (storageKey.isEmpty()) base else "$storageKey-$base"
