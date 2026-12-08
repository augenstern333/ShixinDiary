package cn.shixin.diary

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val account by lazy { ViewModelProvider(this)[AccountViewModel::class.java] }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val clear = android.graphics.Color.TRANSPARENT
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(clear, clear),
            navigationBarStyle = SystemBarStyle.light(clear, clear)
        )
        setContent {
            DiaryTheme {
                val diary = account.diary
                if (diary == null) AccountScreen(account)
                else CompositionLocalProvider(LocalDiaryStorageKey provides diary.storageKey) {
                    ShixinApp(diary, account)
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        account.diary?.flushDrafts()
    }
}

private val tabs = listOf(
    Screen.HOME to DiaryGlyph.HOME,
    Screen.DIARY to DiaryGlyph.BOOK,
    Screen.REVIEW to DiaryGlyph.CHART,
    Screen.PARTNER to DiaryGlyph.CAT
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShixinApp(vm: DiaryViewModel, account: AccountViewModel) {
    val screen = vm.screen
    val entries by vm.entries.collectAsState(initial = emptyList())
    val displayedEntries = remember(entries, vm.demoEntries) { entries.withDemoDiaries(vm.demoEntries) }
    val drafts by vm.drafts.collectAsState(initial = emptyList())
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val keyboard = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val rootScreen = tabs.any { it.first == screen }
    val showDiaryFab = !keyboard && (screen == Screen.DIARY || screen == Screen.REVIEW)
    val scrollBottomPadding = if (showDiaryFab) 88.dp else 16.dp
    val toast: (String) -> Unit = { message ->
        focus.clearFocus()
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(message, duration = SnackbarDuration.Short)
        }
    }

    val permissions by vm.consentState.collectAsState()
    val emotionResults by vm.emotionOverview.collectAsState()
    LaunchedEffect(screen, entries, permissions, emotionResults, vm.ready) {
        if (screen == Screen.HOME) vm.refreshCarePrompt()
        if (screen == Screen.HOME && vm.catGreeting) vm.refreshCatGreeting()
    }

    LaunchedEffect(vm.storageError) {
        vm.storageError?.let {
            vm.clearError()
            toast(it)
        }
    }
    val onBack: () -> Unit = {
        if (screen == Screen.EDIT) vm.leaveEditor(toast) else vm.back()
    }
    BackHandler(enabled = vm.canGoBack, onBack = onBack)
    Scaffold(
        modifier = Modifier.fillMaxSize().background(warmBackdrop).imePadding(),
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            if (!rootScreen) {
                TopAppBar(
                    title = {
                        if (screen == Screen.CHAT) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                PartnerCatArt(Modifier.size(36.dp))
                                Text(screen.title, style = MaterialTheme.typography.titleMedium)
                            }
                        } else {
                            Text(if (screen == Screen.EDIT) vm.editorTitle else screen.title)
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Cream, titleContentColor = Ink)
                )
            }
        },
        bottomBar = {
            if (rootScreen && !keyboard) {
                Column {
                    if (screen == Screen.HOME) HomeActions(vm)
                    NavigationBar(containerColor = Paper, contentColor = Ink, tonalElevation = 0.dp) {
                        tabs.forEach { (destination, glyph) ->
                            NavigationBarItem(
                                selected = screen == destination,
                                onClick = { if (screen != destination) vm.tab(destination) },
                                icon = { Glyph(glyph, tint = if (screen == destination) Accent else Ink) },
                                label = { Text(destination.title) },
                                colors = NavigationBarItemDefaults.colors(
                                    indicatorColor = PeachSoft, selectedTextColor = Accent, unselectedTextColor = Muted
                                )
                            )
                        }
                    }
                }
            }
        },
        floatingActionButton = {
            if (showDiaryFab) NewDiaryButton(onClick = { vm.edit() })
        },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            if (!vm.ready) {
                Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
                    if (vm.loading) CircularProgressIndicator()
                    else EmptyPaper("无法打开本地日记", "可以重试读取。", "重试", vm::loadDrafts)
                }
                return@Box
            }
            when (screen) {
                Screen.HOME -> {
                    HomeScreen(vm, displayedEntries, drafts) { toast("日记已保存") }
                    if (!keyboard) HomeCatOverlay(
                        vm, Modifier.align(Alignment.BottomStart).padding(start = 24.dp, end = 16.dp, bottom = 6.dp)
                    )
                }
                Screen.DIARY -> DiaryScreen(vm, displayedEntries, scrollBottomPadding)
                Screen.REVIEW -> ReviewScreen(vm, entries, scrollBottomPadding)
                Screen.PARTNER -> PartnerScreen(vm)
                Screen.CHAT -> ChatScreen(vm)
                Screen.DRAFTS -> DraftsScreen(vm, drafts)
                Screen.EDIT -> EditorScreen(vm, toast)
                Screen.SEARCH -> SearchScreen(vm)
                Screen.CONSENT -> ConsentScreen(vm, account)
                Screen.DETAIL -> {
                    val entry = displayedEntries.firstOrNull { it.id == vm.detailId }
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                        if (entry == null) EmptyPaper("这篇日记已移除", "可以返回查看其他日记。", "返回", vm::back)
                        else DiaryDetailCard(vm, entry, { vm.edit(entry = entry) }, {
                            vm.deleteEntry(entry.id) {
                                vm.back()
                                toast("日记已删除")
                            }
                        })
                    }
                }
            }
        }
    }
}
