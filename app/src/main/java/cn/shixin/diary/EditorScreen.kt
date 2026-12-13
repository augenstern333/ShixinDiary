package cn.shixin.diary

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditorScreen(vm: DiaryViewModel, onSaved: (String) -> Unit) {
    val form = vm.input
    var showExtras by rememberSaveable { mutableStateOf(form.mood != null || form.images.isNotEmpty() || form.tags.isNotEmpty()) }
    var tagText by remember { mutableStateOf("") }
    // 系统照片选择器最多返回六个 Uri，后续由 ViewModel 导入手机私有目录。
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(6)) { uris ->
        vm.addPhotos(uris)
    }
    fun pickImages() {
        photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }
    LaunchedEffect(vm.photoPickerRequested) {
        if (vm.photoPickerRequested) {
            showExtras = true
            vm.consumePhotoPickerRequest()
            pickImages()
        }
    }
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(13.dp)
        ) {
            PaperCard(Modifier.padding(top = 9.dp)) {
                OutlinedTextField(form.title, { vm.changeInput(vm.input.copy(title = it)) }, Modifier.fillMaxWidth(),
                    enabled = !vm.busy, singleLine = true, label = { Text("标题（可选）") }, shape = RoundedCornerShape(14.dp))
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(form.body, { vm.changeInput(vm.input.copy(body = it)) }, Modifier.fillMaxWidth(),
                    enabled = !vm.busy, minLines = 6, label = { Text("正文") }, placeholder = { Caption("今天发生了什么？") }, shape = RoundedCornerShape(14.dp))
            }
            PaperCard(innerPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("心情 · 图片 · 标签", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { showExtras = !showExtras }) { Text(if (showExtras) "收起" else "展开") }
                }
            }
            if (showExtras) {
            PaperCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Glyph(DiaryGlyph.MOOD, tint = Accent)
                    Text("心情", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleMedium)
                }
                Mood.entries.chunked(3).forEach { moods ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        moods.forEach { mood ->
                            FilterChip(
                                selected = form.mood == mood,
                                onClick = { vm.changeInput(vm.input.copy(mood = mood.takeUnless { it == form.mood })) },
                                modifier = Modifier.weight(1f),
                                enabled = !vm.busy,
                                label = { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Text(mood.title) } },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = PeachSoft, selectedLabelColor = Accent
                                )
                            )
                        }
                    }
                }
            }
            PaperCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Glyph(DiaryGlyph.PHOTO, tint = Accent)
                    Text("图片", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleMedium)
                    TextButton(enabled = form.images.size < 6 && !vm.busy, onClick = ::pickImages) { Text("从相册选择") }
                }
                if (form.images.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        form.images.forEach { uri ->
                            Box {
                                EntryImage(uri, Modifier.size(78.dp).clip(RoundedCornerShape(12.dp)))
                                FilledTonalIconButton(
                                    onClick = { vm.changeInput(vm.input.copy(images = form.images - uri)) },
                                    modifier = Modifier.align(Alignment.TopEnd).size(30.dp)
                                ) { Icon(Icons.Default.Close, "移除图片", modifier = Modifier.size(17.dp)) }
                            }
                        }
                    }
                }
            }
            PaperCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Glyph(DiaryGlyph.TAG, tint = Accent)
                    Text("标签", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleMedium)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    form.tags.forEach { tag ->
                        InputChip(selected = true, onClick = { vm.changeInput(vm.input.copy(tags = form.tags - tag)) },
                            label = { Text(tag) }, trailingIcon = { Icon(Icons.Default.Close, "移除标签", Modifier.size(13.dp)) })
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(tagText, { tagText = it }, Modifier.weight(1f),
                        singleLine = true, placeholder = { Caption("例如：生活") }, label = { Text("添加标签") })
                    TextButton(enabled = tagText.isNotBlank() && !vm.busy, onClick = {
                        vm.changeInput(vm.input.copy(tags = (form.tags + tagText.trim()).distinct()))
                        tagText = ""
                    }) { Text("添加") }
                }
            }
        }
        }
        Surface(color = Paper, shadowElevation = 1.dp) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = { vm.saveEditor(true, onSaved) },
                    modifier = Modifier.heightIn(min = 46.dp),
                    enabled = form.hasContent && !vm.busy
                ) { Text("存为草稿") }
                PrimaryButton(
                    "保存日记", { vm.saveEditor(false, onSaved) },
                    form.body.isNotBlank() && !vm.busy, Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
fun DraftsScreen(vm: DiaryViewModel, drafts: List<Draft>) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (vm.quick.isBlank() && drafts.isEmpty()) {
            EmptyPaper("草稿箱是空的", "随手记和自动保存的草稿会出现在这里。", "写日记") { vm.edit() }
        }
        if (vm.quick.isNotBlank()) {
            DraftCard("首页随手记", vm.quick, onOpen = { vm.edit(fromQuick = true) }, onDelete = vm::deleteQuick)
        }
        drafts.forEach { draft ->
            DraftCard(draft.input.title.ifBlank { "未完成的日记" }, draft.input.body,
                onOpen = { vm.edit(draft = draft) }, onDelete = { vm.deleteDraft(draft.id) })
        }
    }
}

@Composable
private fun DraftCard(title: String, body: String, onOpen: () -> Unit, onDelete: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    PaperCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable(role = Role.Button, onClick = onOpen)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(body.ifBlank { "无正文" }, color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = { confirm = true }) { Icon(Icons.Default.Delete, "删除草稿", tint = Muted) }
        }
    }
    if (confirm) {
        AlertDialog(onDismissRequest = { confirm = false }, title = { Text("删除草稿？") },
            confirmButton = { TextButton(onClick = { confirm = false; onDelete() }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } })
    }
}
