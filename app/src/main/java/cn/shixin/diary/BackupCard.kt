package cn.shixin.diary

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.LocalDate

@Composable
internal fun BackupCard(vm: DiaryViewModel) {
    // 由系统文件选择器提供备份 ZIP 的写入位置，后续交给 ViewModel 导出。
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        uri?.let(vm::exportBackup)
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::previewBackup)
    }
    DisposableEffect(vm) { onDispose { vm.dismissBackupPreview() } }
    PaperCard {
        Text("日记备份", style = MaterialTheme.typography.titleMedium)
        Caption("日记、草稿与图片，不含聊天和 AI 分析。")
        if (vm.backupStatus != "备份文件保存在你选择的位置。") Caption(vm.backupStatus)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(enabled = !vm.backupBusy, onClick = { export.launch("拾心日记-${LocalDate.now()}.zip") }) { Text("导出备份") }
            TextButton(enabled = !vm.backupBusy, onClick = {
                restore.launch(arrayOf("application/zip", "application/octet-stream", "application/x-zip-compressed"))
            }) { Text("导入备份") }
        }
    }
    vm.backupPreview?.let { preview ->
        AlertDialog(
            onDismissRequest = vm::dismissBackupPreview,
            title = { Text("确认恢复备份") },
            text = { Text("包含 ${preview.diaries.size} 篇日记、${preview.drafts.size} 篇草稿和 ${preview.imageNames.size} 张图片。\n\n同编号的现有记录会跳过，不覆盖。草稿恢复到草稿箱，导入的日记不会自动上传分析。") },
            confirmButton = { TextButton(enabled = !vm.backupBusy, onClick = vm::importBackup) {
                Text(if (vm.backupBusy) "正在恢复…" else "恢复")
            } },
            dismissButton = { TextButton(enabled = !vm.backupBusy, onClick = vm::dismissBackupPreview) { Text("取消") } }
        )
    }
}
