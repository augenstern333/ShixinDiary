package cn.shixin.diary

import android.content.ContentResolver
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.io.IOException
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class ImageMetadata(val file: String, val mimeType: String, val width: Int, val height: Int)

internal const val IMAGE_DIRECTORY = "diary-images"

internal fun diaryImageDirectory(context: Context, storageKey: String) =
    File(context.filesDir, accountStorageName(IMAGE_DIRECTORY, storageKey))

internal class DiaryImages(private val resolver: ContentResolver, private val directory: File) {
    fun backupFile(name: String): File {
        require(storedImageName.matches(name))
        return File(directory, name)
    }

    suspend fun restore(file: File, name: String) = withContext(Dispatchers.IO) {
        require(storedImageName.matches(name))
        describe(file)
        if (!directory.exists() && !directory.mkdirs()) throw IOException("Cannot create image directory")
        val target = backupFile(name)
        if (!target.exists()) file.copyTo(target)
    }

    // 通过系统提供的 Uri 读取照片，按文件内容的 SHA-256 命名，同一内容复用已有文件。
    // 添加照片会把相册文件复制到应用私有目录。图片本身不随情绪分析或聊天请求发送。
    suspend fun copy(uri: Uri): ImageMetadata = withContext(Dispatchers.IO) {
        if (!directory.exists() && !directory.mkdirs()) throw IOException("Cannot create image directory")
        val staging = File(directory, UUID.randomUUID().toString() + ".tmp")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val source = resolver.openInputStream(uri) ?: throw IOException("Cannot open selected image")
            DigestInputStream(source, digest).use { input -> staging.outputStream().use { input.copyTo(it) } }
            val image = describe(staging)
            val file = digest.digest().toHex()
            val destination = File(directory, file)
            if (!destination.exists() && !staging.renameTo(destination)) throw IOException("Cannot save selected image")
            image.copy(file = file)
        } finally {
            staging.delete()
        }
    }

    suspend fun info(path: String): ImageMetadata = withContext(Dispatchers.IO) {
        if (!storedImageName.matches(path)) throw IOException("Invalid image reference")
        describe(File(directory, path))
    }

    suspend fun clean(keep: Set<String>) = withContext(Dispatchers.IO) {
        // An interrupted commit can leave an orphan. Retry any unsuccessful deletion on the next write or launch.
        directory.listFiles()?.forEach { file ->
            if (file.isFile && file.name !in keep) file.delete()
        }
    }

    private fun describe(file: File): ImageMetadata {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        val mime = bounds.outMimeType
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || mime == null) throw IOException("Unsupported image")
        return ImageMetadata(file.name, mime, bounds.outWidth, bounds.outHeight)
    }

    companion object {
        val storedImageName = Regex("[a-f0-9]{64}")
    }
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }
