package cn.shixin.diary

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private fun Entry.currentEmotion(outcomes: Map<String, EmotionOverview>) =
    outcomes[id]?.takeIf { it.contentVersion == contentVersion && it.contentHash == contentHash }

internal fun List<Entry>.emotionBuckets(outcomes: Map<String, EmotionOverview>): Map<String, Int> =
    groupingBy { it.currentEmotion(outcomes)?.effectiveTitle ?: "未分析" }.eachCount()

internal fun Entry.analysisBadge(outcomes: Map<String, EmotionOverview>): String? {
    if (isSample) return demoAnalysisTitle()
    val current = currentEmotion(outcomes) ?: return null
    return current.effectiveTitle.takeUnless { it == "未分析" } ?: when (current.taskState) {
        "PENDING" -> "待分析"
        "RUNNING" -> "分析中"
        "FAILED" -> "待重试"
        else -> null
    }
}

@Composable
internal fun EmotionDetail(vm: DiaryViewModel, entry: Entry) {
    val overview by vm.emotionOverview.collectAsState()
    val consent by vm.consentState.collectAsState()
    val granted = consent.any { it.purpose == EmotionConsentKind.EMOTION.key && it.granted }
    val current = entry.currentEmotion(overview)
    var choosing by remember(entry.id) { mutableStateOf(false) }
    var showHistory by remember(entry.id) { mutableStateOf(false) }
    val isActive = current?.taskState in listOf("PENDING", "RUNNING")
    val corrected = current?.correction in listOf("SET_EMOTION", "MARK_NO_CLEAR")
    val outcome = current?.effectiveTitle ?: "未分析"
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Text("主要情绪", style = MaterialTheme.typography.titleMedium)
        AnalysisBadge(outcome)
    }
    val status = when {
        current?.taskState == "RUNNING" -> "正在分析"
        current?.taskState == "PENDING" -> if (current.error == null) "等待网络或分析服务" else "等待重试"
        current?.taskState == "FAILED" -> when (current.error) {
            "AUTH_REQUIRED" -> "上次鉴权失败，可重试或在设置更新凭据"
            "LOCAL_NETWORK_PERMISSION" -> "需要允许应用访问本机服务"
            "BODY_TOO_LARGE" -> "正文超过服务接受的大小"
            "INVALID_RESPONSE" -> "服务返回了无法识别的结果"
            else -> "分析失败，可以重试"
        }
        !granted -> "情绪分析未授权"
        corrected -> "使用你的整篇修正"
        current?.inferenceStatus != null -> "MacBERT 分析结果"
        else -> "等待分析"
    }
    Caption(status)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        val needsConnection = !vm.serviceConfigured || !vm.sessionConfigured || !canReachLocalEmotionService(LocalContext.current)
        TextButton(enabled = !vm.busy && !isActive, onClick = {
            if (!granted || needsConnection) vm.open(Screen.CONSENT) else vm.analyze(entry)
        }) {
            Text(when {
                !granted -> "去授权"
                needsConnection -> "连接服务"
                current?.taskState == "FAILED" -> "重试"
                current?.inferenceStatus != null -> "重新分析"
                else -> "分析情绪"
            })
        }
        TextButton(enabled = !vm.busy, onClick = { choosing = true }) { Text("修正主情绪") }
    }
    TextButton(onClick = { showHistory = true }) { Text("分析记录") }

    if (choosing) {
        fun correct(kind: CorrectionKind, label: EmotionLabel? = null) {
            vm.correct(entry, kind, label)
            choosing = false
        }
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text("修正整篇主情绪") },
            text = {
                Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                    TextButton(onClick = { correct(CorrectionKind.MARK_NO_CLEAR) }) { Text("无明显情绪") }
                    EmotionLabel.entries.forEach { label ->
                        TextButton(onClick = { correct(CorrectionKind.SET_EMOTION, label) }) { Text(label.title) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { choosing = false }) { Text("关闭") }
            },
            dismissButton = {
                if (corrected) TextButton(onClick = { correct(CorrectionKind.CLEAR_CORRECTION) }) { Text("撤销纠正") }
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
