package cn.shixin.diary

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

internal data class BackupDiary(val entry: Entry, val createdAt: Long, val updatedAt: Long, val zoneId: String?)
internal data class BackupPreview(val directory: File, val diaries: List<BackupDiary>, val drafts: List<Draft>, val imageNames: Set<String>) {
    fun discard() { directory.deleteRecursively() }
}
internal data class BackupImportResult(val diaries: Int, val drafts: Int, val skipped: Int)

internal object DiaryBackup {
    private const val MAX_ARCHIVE = 512L * 1024 * 1024
    private const val MAX_MANIFEST = 32L * 1024 * 1024
    private const val MAX_IMAGE = 64L * 1024 * 1024

    private fun record(id: String, input: EntryInput, date: LocalDate) = JSONObject()
        .put("id", id).put("title", input.title).put("body", input.body).put("date", date.toString())
        .put("mood", input.mood?.name ?: JSONObject.NULL).put("tags", JSONArray(input.tags))
        .put("images", JSONArray(input.images))

    fun write(output: OutputStream, diaries: List<BackupDiary>, drafts: List<Draft>, imageFile: (String) -> File) {
        val manifest = JSONObject().put("format", "shixin-diary-backup").put("version", 1)
            .put("diaries", JSONArray().apply {
                diaries.forEach { item ->
                    put(record(item.entry.id, item.entry.toInput(), item.entry.date)
                        .put("content_version", item.entry.contentVersion).put("created_at", item.createdAt)
                        .put("updated_at", item.updatedAt).put("zone_id", item.zoneId ?: JSONObject.NULL))
                }
            }).put("drafts", JSONArray().apply {
                drafts.forEach { draft -> put(record(draft.id, draft.input, draft.date)
                    .put("created_at", draft.createdAt).put("zone_id", draft.zoneId)) }
            })
        val bytes = manifest.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_MANIFEST) { "备份内容过大，请减少单次备份数据。" }
        val images = (diaries.flatMap { it.entry.images } + drafts.flatMap { it.input.images }).toSet()
        val files = images.associateWith(imageFile)
        require(files.values.all { it.isFile && it.length() <= MAX_IMAGE }) { "图片丢失或超过备份大小限制。" }
        require(bytes.size + files.values.sumOf(File::length) <= MAX_ARCHIVE) { "备份超过 512 MB 限制。" }
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json")); zip.write(bytes); zip.closeEntry()
            files.forEach { (name, file) ->
                zip.putNextEntry(ZipEntry("images/$name"))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    fun read(input: InputStream, cache: File): BackupPreview {
        val directory = File(cache, "diary-restore-${UUID.randomUUID()}")
        check(directory.mkdirs()) { "无法准备导入目录。" }
        try {
            var total = 0L
            var manifest: JSONObject? = null
            val seen = mutableSetOf<String>()
            val images = mutableSetOf<String>()
            ZipInputStream(input).use { zip ->
                while (true) {
                    val item = zip.nextEntry ?: break
                    require(seen.add(item.name) && seen.size <= 50_000 && !item.isDirectory) { "备份包含重复或无效文件。" }
                    val imageName = item.name.removePrefix("images/")
                    require(item.name == "manifest.json" ||
                        (item.name.startsWith("images/") && DiaryImages.storedImageName.matches(imageName))) { "备份文件路径无效。" }
                    val target = File(directory, if (item.name == "manifest.json") "manifest.json" else imageName)
                    val limit = if (item.name == "manifest.json") MAX_MANIFEST else MAX_IMAGE
                    var size = 0L
                    val digest = MessageDigest.getInstance("SHA-256")
                    target.outputStream().use { output ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = zip.read(buffer)
                            if (count < 0) break
                            size += count; total += count
                            require(size <= limit && total <= MAX_ARCHIVE) { "备份超过允许的大小。" }
                            output.write(buffer, 0, count); digest.update(buffer, 0, count)
                        }
                    }
                    if (item.name == "manifest.json") manifest = JSONObject(target.readText(Charsets.UTF_8))
                    else {
                        require(digest.digest().toHex() == imageName) { "图片校验失败，备份可能已损坏。" }
                        images.add(imageName)
                    }
                    zip.closeEntry()
                }
            }
            val data = requireNotNull(manifest) { "找不到备份清单。" }
            require(data.getString("format") == "shixin-diary-backup" && data.getInt("version") == 1) { "不支持这个备份版本。" }
            val ids = mutableSetOf<String>()
            fun validateId(value: JSONObject): String = value.getString("id").also {
                require(UUID.fromString(it).toString() == it && ids.add(it)) { "备份编号无效或重复。" }
            }
            fun strings(value: JSONArray) = List(value.length()) { value.getString(it) }
            fun entryInput(value: JSONObject): EntryInput {
                val mood = if (value.isNull("mood")) null else Mood.valueOf(value.getString("mood"))
                val paths = strings(value.getJSONArray("images"))
                require(paths.size <= 6 && paths.distinct().size == paths.size && paths.all { it in images }) { "备份缺少图片。" }
                return EntryInput(value.getString("title"), value.getString("body"), mood,
                    strings(value.getJSONArray("tags")).map(String::trim).filter(String::isNotEmpty).distinct(), paths)
            }
            val diaryArray = data.getJSONArray("diaries")
            val draftArray = data.getJSONArray("drafts")
            require(diaryArray.length() + draftArray.length() <= 20_000) { "备份记录数过多。" }
            val diaries = List(diaryArray.length()) { index ->
                val item = diaryArray.getJSONObject(index)
                val id = validateId(item)
                val content = entryInput(item)
                val version = item.getLong("content_version")
                require(content.body.isNotBlank() && version > 0) { "日记正文或版本无效。" }
                val entry = Entry(id, content.title, content.body, LocalDate.parse(item.getString("date")),
                    content.mood, content.tags, content.images, version,
                    MessageDigest.getInstance("SHA-256").digest(content.body.toByteArray(Charsets.UTF_8)).toHex())
                BackupDiary(entry, item.getLong("created_at"), item.getLong("updated_at"),
                    if (item.isNull("zone_id")) null else item.getString("zone_id"))
            }
            val drafts = List(draftArray.length()) { index ->
                val item = draftArray.getJSONObject(index)
                val content = entryInput(item)
                require(content.hasContent) { "备份包含空草稿。" }
                Draft(validateId(item), content, DraftSource.FULL_EDITOR, null,
                    LocalDate.parse(item.getString("date")), item.getString("zone_id"), item.getLong("created_at"))
            }
            return BackupPreview(directory, diaries, drafts, images)
        } catch (error: Exception) {
            directory.deleteRecursively()
            throw error
        }
    }
}
