package cn.shixin.diary

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal fun Entry.currentEmotion(outcomes: Map<String, EmotionOverview>) =
    outcomes[id]?.takeIf { it.contentVersion == contentVersion && it.contentHash == contentHash }

internal fun Entry.effectiveDiaryEmotion(outcomes: Map<String, EmotionOverview>): EffectiveDiaryEmotion =
    currentEmotion(outcomes).effectiveEmotion(body)

internal fun List<Entry>.emotionBuckets(outcomes: Map<String, EmotionOverview>): Map<String, Int> =
    groupingBy { it.effectiveDiaryEmotion(outcomes).title }.eachCount()

internal fun Entry.analysisBadge(outcomes: Map<String, EmotionOverview>): String? {
    if (isSample) return demoAnalysisTitle()
    val current = currentEmotion(outcomes)
    return current.effectiveEmotion(body).badgeTitle.takeUnless { it == "未分析" } ?: when (current?.taskState) {
        "PENDING" -> "待分析"
        "RUNNING" -> "分析中"
        "FAILED" -> "待重试"
        else -> null
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EmotionDetail(vm: DiaryViewModel, entry: Entry, modifier: Modifier = Modifier) {
    val overview by vm.emotionOverview.collectAsState()
    val consent by vm.consentState.collectAsState()
    val granted = consent.any { it.purpose == EmotionConsentKind.EMOTION.key && it.granted }
    val current = entry.currentEmotion(overview)
    val taskState = current?.taskState
    val isActive = taskState == "PENDING" || taskState == "RUNNING"
    val failed = taskState == "FAILED"
    val corrected = current?.correction in listOf("SET_EMOTION", "MARK_NO_CLEAR")
    val outcome = remember(entry.body, current) { current.effectiveEmotion(entry.body) }
    val coarseOnly = outcome.polaritySource == DiaryEmotionSource.POLARITY_RULE
    val badge = if (outcome.badgeTitle == "未分析" && taskState == "RUNNING") "正在分析" else outcome.badgeTitle
    val connected = vm.serviceConfigured && vm.sessionConfigured && canReachLocalEmotionService(LocalContext.current)
    val error = current?.error
    val credentialFailure = failed && error in setOf("AUTH_REQUIRED", "CREDENTIAL_MISSING", "SESSION_EXPIRED", "LOCAL_NETWORK_PERMISSION")
    val bodyTooLarge = failed && error == "BODY_TOO_LARGE"
    var choosing by remember(entry.id) { mutableStateOf(false) }
    var showHistory by remember(entry.id) { mutableStateOf(false) }
    var showMenu by remember(entry.id) { mutableStateOf(false) }

    val analysisAction = when {
        !granted -> "去授权"
        !connected -> "连接服务"
        failed -> "重试分析"
        current?.inferenceStatus != null -> "重新分析"
        else -> "分析情绪"
    }
    fun analyze() {
        if (!granted || !connected) vm.open(Screen.CONSENT) else vm.analyze(entry)
    }

    Column(modifier.fillMaxWidth()) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    if (coarseOnly) "情绪倾向" else "主要情绪",
                    style = MaterialTheme.typography.labelMedium,
                    color = Muted
                )
                AnalysisBadge(badge)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    enabled = !vm.busy,
                    onClick = { choosing = true },
                    modifier = Modifier.semantics { contentDescription = "修正主情绪" },
                    contentPadding = PaddingValues(horizontal = 6.dp)
                ) { Text("修正") }
                Box {
                    IconButton(onClick = { showMenu = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "情绪操作", tint = Muted)
                    }
                    DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(analysisAction) },
                            enabled = !vm.busy && !isActive,
                            onClick = { showMenu = false; analyze() }
                        )
                        DropdownMenuItem(
                            text = { Text("分析记录") },
                            onClick = { showMenu = false; showHistory = true }
                        )
                        if (corrected) {
                            DropdownMenuItem(
                                text = { Text("撤销修正") },
                                enabled = !vm.busy,
                                onClick = {
                                    showMenu = false
                                    vm.correct(entry, CorrectionKind.CLEAR_CORRECTION)
                                }
                            )
                        }
                    }
                }
            }
        }

        val taskStatus = when {
            taskState == "RUNNING" && badge != "正在分析" -> "正在分析"
            taskState == "PENDING" -> if (error == null) "等待分析" else "等待重试"
            failed -> when (error) {
                "AUTH_REQUIRED" -> "连接凭据无效或已过期"
                "CREDENTIAL_MISSING" -> "尚未填写情绪分析凭据"
                "SESSION_EXPIRED" -> "连接凭据已过期"
                "NETWORK_ERROR" -> "无法连接分析服务"
                "TIMEOUT" -> "分析请求超时"
                "SERVICE_UNAVAILABLE" -> "分析服务暂不可用"
                "LOCAL_NETWORK_PERMISSION" -> "需要允许访问本机服务"
                "BODY_TOO_LARGE" -> "正文超过分析服务长度限制"
                "INVALID_RESPONSE" -> "服务返回了无法识别的结果"
                else -> "分析失败"
            }
            else -> null
        }
        val status = listOfNotNull("具体情绪不确定".takeIf { coarseOnly }, taskStatus).joinToString(" · ")
        val recoveryAction = when {
            isActive -> null
            !granted && (failed || badge == "未分析") -> "去授权"
            granted && (credentialFailure || (!connected && (failed || badge == "未分析"))) -> "连接服务"
            failed && !bodyTooLarge -> "重试"
            else -> null
        }
        if (status.isNotEmpty() || recoveryAction != null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = if (recoveryAction == null) 8.dp else 0.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (status.isNotEmpty()) Caption(status, Modifier.weight(1f))
                if (recoveryAction != null) {
                    TextButton(
                        enabled = !vm.busy,
                        onClick = {
                            if (recoveryAction == "重试") vm.analyze(entry) else vm.open(Screen.CONSENT)
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) { Text(recoveryAction) }
                }
            }
        }
    }

    if (choosing) {
        EmotionPicker(
            selectedTitle = outcome.label?.title ?: "无明显情绪".takeIf { outcome.status == InferenceStatus.NO_CLEAR },
            onDismiss = { choosing = false },
            onSelect = { kind, label ->
                vm.correct(entry, kind, label)
                choosing = false
            }
        )
    }
    if (showHistory) {
        val history by remember(entry.id) { vm.emotionHistory(entry.id) }.collectAsState(initial = emptyList())
        AlertDialog(
            onDismissRequest = { showHistory = false },
            title = { Text("模型原始结果") },
            text = {
                Column(Modifier.heightIn(max = 310.dp).verticalScroll(rememberScrollState())) {
                    if (history.isEmpty()) Caption("还没有成功的分析记录。")
                    history.forEach { result ->
                        val label = when (result.inferenceStatus) {
                            "no_clear_emotion" -> "无明显情绪"
                            "uncertain" -> "无法判断"
                            else -> EmotionLabel.fromCode(result.primaryEmotion)?.title ?: "未分析"
                        }
                        Caption("正文第 ${result.contentVersion} 版 · $label · ${result.modelVersion}", Modifier)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showHistory = false }) { Text("关闭") } }
        )
    }
}

@Composable
private fun EmotionPicker(
    selectedTitle: String?,
    onDismiss: () -> Unit,
    onSelect: (CorrectionKind, EmotionLabel?) -> Unit
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(
            Modifier.widthIn(max = 424.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            val columns = if (maxWidth >= 310.dp && LocalDensity.current.fontScale <= 1.25f) 3 else 2
            Surface(
                modifier = Modifier.fillMaxWidth().heightIn(max = minOf(maxHeight, 550.dp)),
                color = Paper,
                shape = RoundedCornerShape(24.dp),
                border = BorderStroke(1.dp, Line)
            ) {
                Column(Modifier.padding(start = 16.dp, top = 17.dp, end = 16.dp, bottom = 6.dp)) {
                    Text("修正主情绪", style = MaterialTheme.typography.titleLarge, color = Ink)
                    Caption("点选即应用", Modifier.padding(top = 2.dp))
                    Spacer(Modifier.height(12.dp))

                    Column(
                        Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).selectableGroup(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        EmotionLabel.entries.chunked(columns).forEach { labels ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                labels.forEach { label ->
                                    EmotionPickerOption(
                                        label.title, selectedTitle == label.title, Modifier.weight(1f)
                                    ) { onSelect(CorrectionKind.SET_EMOTION, label) }
                                }
                                repeat(columns - labels.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }

                        EmotionPickerOption(
                            "无明显情绪", selectedTitle == "无明显情绪", Modifier.fillMaxWidth(), compact = true
                        ) { onSelect(CorrectionKind.MARK_NO_CLEAR, null) }
                    }

                    HorizontalDivider(Modifier.padding(top = 10.dp), color = Line)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onDismiss) { Text("取消") }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmotionPickerOption(
    title: String,
    selected: Boolean,
    modifier: Modifier,
    compact: Boolean = false,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(13.dp)
    Surface(
        modifier = modifier.heightIn(min = if (compact) 48.dp else 53.dp).clip(shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        shape = shape,
        color = analysisColor(title).copy(alpha = if (selected) 1f else .54f),
        border = if (selected) BorderStroke(1.5.dp, Accent) else null
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (compact) {
                Row(
                    Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(analysisSymbol(title), Modifier.clearAndSetSemantics {}, color = Muted)
                    Text(title, style = MaterialTheme.typography.labelLarge, color = Ink)
                }
            } else {
                Column(Modifier.padding(horizontal = 3.dp, vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(analysisSymbol(title), Modifier.clearAndSetSemantics {},
                        style = MaterialTheme.typography.titleMedium, color = if (selected) Accent else Muted)
                    Text(title, style = MaterialTheme.typography.labelLarge, color = Ink, textAlign = TextAlign.Center)
                }
            }
            if (selected) {
                Icon(Icons.Default.Check, contentDescription = null, tint = Accent,
                    modifier = Modifier.align(Alignment.TopEnd).padding(5.dp).size(13.dp))
            }
        }
    }
}
