package cn.shixin.diary

import android.app.Application
import android.database.SQLException
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import java.io.IOException
import java.security.GeneralSecurityException
import kotlinx.coroutines.launch

internal class AccountViewModel(private val application: Application) : AndroidViewModel(application) {
    private val accounts = AccountStore(AccountDatabase.get(application))
    private val diaryStore = ViewModelStore()

    var profile by mutableStateOf<AccountProfile?>(null)
        private set
    var diary by mutableStateOf<DiaryViewModel?>(null)
        private set
    var loaded by mutableStateOf(false)
        private set
    var hasAccounts by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    init { load() }

    fun load() = runOperation {
        hasAccounts = accounts.hasAccounts()
        accounts.active()?.let(::open)
        loaded = true
    }

    fun login(username: String, password: String) = runOperation {
        open(accounts.login(username, password))
    }

    fun register(username: String, password: String, confirmation: String) = runOperation {
        val account = accounts.register(username, password, confirmation)
        hasAccounts = true
        open(account)
    }

    fun logout() {
        val account = profile ?: return
        val journal = diary ?: return
        if (journal.busy || journal.backupBusy) return
        runOperation {
            journal.saveDrafts()
            accounts.logout(account)
            diaryStore.clear()
            diary = null
            profile = null
        }
    }

    fun clearError() { error = null }

    override fun onCleared() { diaryStore.clear() }

    private fun open(account: AccountProfile) {
        val factory = viewModelFactory { initializer { DiaryViewModel(application, account.storageKey) } }
        diary = ViewModelProvider(diaryStore, factory)[DiaryViewModel::class.java]
        profile = account
    }

    private fun runOperation(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        clearError()
        viewModelScope.launch {
            try {
                action()
            } catch (failure: AccountInputError) {
                error = failure.message
            } catch (_: SQLException) {
                error = "无法访问本机账户数据库，请重试。"
            } catch (_: GeneralSecurityException) {
                error = "暂时无法验证密码，请重试。"
            } catch (_: IOException) {
                error = "草稿保存失败，请检查存储空间后重试。"
            } finally {
                busy = false
            }
        }
    }
}

@Composable
internal fun AccountScreen(account: AccountViewModel) {
    var registering by rememberSaveable(account.hasAccounts) { mutableStateOf(!account.hasAccounts) }
    var username by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val changePage = {
        registering = !registering
        password = ""
        confirmation = ""
        account.clearError()
        focus.clearFocus()
    }
    BackHandler(enabled = account.loaded && registering && !account.busy, onBack = changePage)
    Box(
        Modifier.fillMaxSize().background(warmBackdrop).safeDrawingPadding().imePadding(),
        contentAlignment = Alignment.Center
    ) {
        if (!account.loaded && account.busy) {
            CircularProgressIndicator()
            return@Box
        }
        Column(
            Modifier.widthIn(max = 440.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            PartnerCatArt(Modifier.size(84.dp))
            Text("拾心", style = MaterialTheme.typography.headlineLarge)
            PaperCard(innerPadding = PaddingValues(20.dp)) {
                if (!account.loaded) {
                    Text(account.error ?: "无法打开本机账户。", color = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.height(12.dp))
                    PrimaryButton("重试", account::load, modifier = Modifier.fillMaxWidth())
                    return@PaperCard
                }
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(if (registering) "注册本机账户" else "登录本机账户", style = MaterialTheme.typography.headlineSmall)
                    if (registering && !account.hasAccounts) {
                        Caption("首个账户会保留这台设备上的已有日记。")
                    }
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it.take(64); account.clearError() },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !account.busy,
                        singleLine = true,
                        label = { Text("用户名") },
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false)
                    )
                    AccountPasswordField(password, "密码", !account.busy) {
                        password = it
                        account.clearError()
                    }
                    if (registering) {
                        AccountPasswordField(confirmation, "确认密码", !account.busy) {
                            confirmation = it
                            account.clearError()
                        }
                    }
                    account.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    PrimaryButton(
                        if (account.busy) "正在处理…" else if (registering) "注册" else "登录",
                        onClick = {
                            focus.clearFocus()
                            if (registering) account.register(username, password, confirmation)
                            else account.login(username, password)
                        },
                        enabled = !account.busy && username.isNotBlank() && password.isNotEmpty() &&
                            (!registering || confirmation.isNotEmpty()),
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextButton(onClick = changePage, enabled = !account.busy, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                        Text(if (registering) "已有账户，去登录" else "创建账户")
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountPasswordField(value: String, label: String, enabled: Boolean, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.take(128)) },
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = PasswordVisualTransformation()
    )
}

@Composable
internal fun AccountCard(account: AccountViewModel, diary: DiaryViewModel) {
    val profile = account.profile ?: return
    var confirming by remember { mutableStateOf(false) }
    PaperCard {
        Text("本机账户", style = MaterialTheme.typography.titleMedium)
        Caption(profile.username)
        account.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        TextButton(
            enabled = !account.busy && !diary.busy && !diary.backupBusy,
            onClick = { confirming = true }
        ) { Text(if (account.busy) "正在退出…" else "退出登录") }
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("退出登录？") },
            text = { Text("日记和草稿会保留在这个账户中。") },
            confirmButton = { TextButton(onClick = { confirming = false; account.logout() }) { Text("退出登录") } },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("取消") } }
        )
    }
}
