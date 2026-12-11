package io.github.mangi.eta.data.repository

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import io.github.mangi.eta.data.model.ChatWallpaperStyle
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal object ChatWallpaperRepository {
    private const val MAX_EDGE = 1600
    private val fileNamePattern = Regex("[a-f0-9-]{36}\\.webp")
    private val imports = Mutex()

    fun file(context: Context, name: String): File? =
        name.takeIf(fileNamePattern::matches)?.let { File(File(context.filesDir, "chat-wallpaper"), it) }

    suspend fun setFromUri(context: Context, uri: Uri) = imports.withLock {
        val newName = "${UUID.randomUUID()}.webp"
        val target = requireNotNull(file(context, newName))
        try {
            withContext(Dispatchers.IO) {
                check(target.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
                val image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val size = info.size
                    val scale = (MAX_EDGE.toFloat() / maxOf(size.width, size.height)).coerceAtMost(1f)
                    decoder.setTargetSize(
                        (size.width * scale).roundToInt().coerceAtLeast(1),
                        (size.height * scale).roundToInt().coerceAtLeast(1),
                    )
                }
                try {
                    target.outputStream().buffered().use { out ->
                        check(image.compress(Bitmap.CompressFormat.WEBP_LOSSY, 86, out))
                    }
                } finally {
                    image.recycle()
                }
            }
        } catch (failure: Exception) {
            withContext(NonCancellable + Dispatchers.IO) { target.delete() }
            throw failure
        }
        withContext(NonCancellable) {
            var oldName = ""
            try {
                AppearanceSettingsRepository.update { previous ->
                    oldName = previous.chatWallpaperFile
                    previous.copy(chatWallpaperFile = newName, chatWallpaperStyle = ChatWallpaperStyle.CUSTOM)
                }
            } catch (failure: Exception) {
                withContext(Dispatchers.IO) { target.delete() }
                throw failure
            }
            withContext(Dispatchers.IO) { file(context, oldName)?.delete() }
        }
    }
}
