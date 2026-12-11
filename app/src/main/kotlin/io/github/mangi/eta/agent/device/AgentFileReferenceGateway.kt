package io.github.mangi.eta.agent.device

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import io.github.mangi.eta.agent.model.AgentFileReference
import io.github.mangi.eta.agent.model.AgentFileReferenceKind
import io.github.mangi.eta.agent.model.hasUnsupportedControlCharacter
import io.github.mangi.eta.agent.model.isVideoPath
import io.github.mangi.eta.agent.terminal.TerminalPrivateStorage
import io.github.mangi.eta.agent.tool.VideoFrameSampler
import io.github.mangi.eta.core.AgentLogger
import java.io.File
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

internal class AgentFileReferenceGateway(
    private val resolveDocumentPath: (Uri) -> String? = { null },
    private val importDocument: ((Uri) -> Resolution)? = null,
    private val importVideoDocument: ((Uri) -> Resolution)? = null,
    private val rootAvailable: () -> Boolean = { RootAccess.isGranted },
    private val executeRootCommand: (String) -> BoundedRootCommandExecutor.Result,
) {
    constructor(logger: AgentLogger) : this(
        executeRootCommand = { command ->
            BoundedRootCommandExecutor(logger).use { executor ->
                executor.execute(
                    command = command,
                    timeoutMillis = VALIDATION_TIMEOUT_MS,
                    maxOutputBytes = MAX_VALIDATION_OUTPUT_BYTES,
                )
            }
        }
    )

    constructor(
        context: Context,
        logger: AgentLogger,
        rootAvailable: () -> Boolean = { RootAccess.isGranted },
    ) : this(
        resolveDocumentPath = { uri -> queryLocalDocumentPath(context.applicationContext, uri) },
        importDocument = { uri -> importDocumentUri(context.applicationContext, uri) },
        importVideoDocument = { uri -> importDocumentUri(context.applicationContext, uri, AgentFileReferenceKind.Video) },
        rootAvailable = rootAvailable,
        executeRootCommand = { command ->
            BoundedRootCommandExecutor(logger, rootAvailable).use { executor ->
                executor.execute(
                    command = command,
                    timeoutMillis = VALIDATION_TIMEOUT_MS,
                    maxOutputBytes = MAX_VALIDATION_OUTPUT_BYTES,
                )
            }
        },
    )

    /**
     * 视频附件专用入口：content URI 按视频规则导入（大小上限 + 扩展名校验），
     * 已解析出的本地路径则按扩展名判定并直接返回 Video 引用。
     */
    fun resolveVideoUri(uri: Uri): Resolution {
        if (uri.scheme != "content") return resolveVideoPath(uri.path.orEmpty())
        // 先按普通文件解析：媒体库文档常能直接映射到本地绝对路径，免掉一次全量拷贝。
        val mapped = resolveDocumentUri(uri, AgentFileReferenceKind.File)
        if (mapped is Resolution.Success) return resolveVideoPath(mapped.reference.absolutePath)
        val failure = mapped as? Resolution.Failure
        if (failure?.error == Error.InsufficientStorage) return mapped
        return importVideoDocument?.invoke(uri)
            ?: failure
            ?: Resolution.Failure(Error.UnsupportedDocumentProvider)
    }

    /** 按绝对路径判定视频：不是视频扩展名或超过上限时给出专用错误码。 */
    fun resolveVideoPath(rawPath: String): Resolution {
        if (!rawPath.isVideoPath()) return Resolution.Failure(Error.NotAVideo)
        val resolved = resolveAbsolutePath(rawPath, AgentFileReferenceKind.File)
        val success = resolved as? Resolution.Success ?: return resolved
        val size = runCatching { File(success.reference.absolutePath).length() }.getOrDefault(0L)
        if (size > VideoFrameSampler.MAX_VIDEO_BYTES) return Resolution.Failure(Error.VideoTooLarge)
        return Resolution.Success(success.reference.copy(kind = AgentFileReferenceKind.Video))
    }

    fun resolveDocumentUri(
        uri: Uri,
        expectedKind: AgentFileReferenceKind,
    ): Resolution {
        val documentId = runCatching {
            if (DocumentsContract.isTreeUri(uri)) {
                DocumentsContract.getTreeDocumentId(uri)
            } else {
                DocumentsContract.getDocumentId(uri)
            }
        }.getOrNull()
        val mappedPath = documentId?.let { mapPrimaryStorageDocument(uri.authority, it) }
            ?: resolveDocumentPath(uri)
        val resolved = mappedPath?.let { resolveAbsolutePath(it, expectedKind) }
        if (resolved is Resolution.Success) return resolved
        // 视频与普通文件一样只能通过导入拿到本地可读副本：抽帧与解析都要求可 seek 的本地文件。
        if (
            uri.scheme == "content" &&
            (expectedKind == AgentFileReferenceKind.File || expectedKind == AgentFileReferenceKind.Video)
        ) {
            importDocument?.let { return it(uri) }
        }
        return resolved ?: Resolution.Failure(Error.UnsupportedDocumentProvider)
    }

    fun resolveAbsolutePath(
        rawPath: String,
        expectedKind: AgentFileReferenceKind? = null,
    ): Resolution {
        val path = rawPath
        if (
            path.isEmpty() ||
            !path.startsWith('/') ||
            path.hasUnsupportedControlCharacter()
        ) {
            return Resolution.Failure(Error.InvalidPath)
        }
        val localResult = resolveAsApp(path, expectedKind)
        if (localResult is Resolution.Success || !rootAvailable()) return localResult
        if (localResult is Resolution.Failure && localResult.error == Error.TypeMismatch) return localResult
        val result = executeRootCommand(validationCommand(path))
        if (!result.ok) {
            return Resolution.Failure(
                when {
                    result.errorCode in setOf("ROOT_UNAVAILABLE", "ROOT_REQUIRED") -> Error.RootUnavailable
                    result.timedOut -> Error.ValidationTimedOut
                    result.exitCode == EXIT_ROOT_UNAVAILABLE -> Error.RootUnavailable
                    result.exitCode == EXIT_UNSUPPORTED_TYPE -> Error.UnsupportedFileType
                    result.exitCode == EXIT_PATH_NOT_FOUND -> Error.PathNotFound
                    else -> Error.RootUnavailable
                }
            )
        }
        val outputSeparator = result.stdout.indexOf('\n')
        if (outputSeparator <= 0) return Resolution.Failure(Error.InvalidPath)
        val kind = when (result.stdout.substring(0, outputSeparator)) {
            KIND_FILE -> AgentFileReferenceKind.File
            KIND_DIRECTORY -> AgentFileReferenceKind.Directory
            else -> return Resolution.Failure(Error.UnsupportedFileType)
        }
        val canonicalPath = result.stdout.substring(outputSeparator + 1).trimEnd('\n')
        if (
            canonicalPath.isEmpty() ||
            canonicalPath.hasUnsupportedControlCharacter()
        ) {
            return Resolution.Failure(Error.InvalidPath)
        }
        if (expectedKind != null && kind != expectedKind) {
            return Resolution.Failure(Error.TypeMismatch)
        }
        return Resolution.Success(
            AgentFileReference(
                displayName = canonicalPath.substringAfterLast('/').ifBlank { canonicalPath },
                absolutePath = canonicalPath,
                kind = kind,
            )
        )
    }

    private fun resolveAsApp(path: String, expectedKind: AgentFileReferenceKind?): Resolution = try {
        val file = File(path).canonicalFile
        require(!file.path.hasUnsupportedControlCharacter())
        val attributes = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
        val kind = when {
            attributes.isRegularFile -> AgentFileReferenceKind.File
            attributes.isDirectory -> AgentFileReferenceKind.Directory
            else -> null
        }
        when {
            kind == null -> Resolution.Failure(Error.UnsupportedFileType)
            expectedKind != null && expectedKind != kind -> Resolution.Failure(Error.TypeMismatch)
            !Files.isReadable(file.toPath()) ||
                (kind == AgentFileReferenceKind.Directory && !Files.isExecutable(file.toPath())) ->
                Resolution.Failure(Error.AccessDenied)
            else -> Resolution.Success(
                AgentFileReference(
                    displayName = file.name.ifBlank { file.path },
                    absolutePath = file.path,
                    kind = kind,
                ),
            )
        }
    } catch (_: IllegalArgumentException) {
        Resolution.Failure(Error.InvalidPath)
    } catch (_: NoSuchFileException) {
        Resolution.Failure(Error.PathNotFound)
    } catch (_: AccessDeniedException) {
        Resolution.Failure(Error.AccessDenied)
    } catch (_: SecurityException) {
        Resolution.Failure(Error.AccessDenied)
    } catch (_: IOException) {
        Resolution.Failure(Error.AccessDenied)
    }

    internal enum class Error {
        UnsupportedDocumentProvider,
        InvalidPath,
        PathNotFound,
        UnsupportedFileType,
        TypeMismatch,
        RootUnavailable,
        AccessDenied,
        ImportFailed,
        InsufficientStorage,
        ValidationTimedOut,
        /** 选中的文件不是视频扩展名。 */
        NotAVideo,
        /** 视频体积超过抽帧上限。 */
        VideoTooLarge,
    }

    internal sealed interface Resolution {
        data class Success(val reference: AgentFileReference) : Resolution
        data class Failure(val error: Error) : Resolution
    }

    internal companion object {
        const val EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY = "com.android.externalstorage.documents"
        const val SHARED_STORAGE_ROOT = "/storage/emulated/0"

        private const val MEDIA_DOCUMENTS_AUTHORITY = "com.android.providers.media.documents"

        private data class DocumentMetadata(
            val displayName: String?,
            val declaredSize: Long,
        )

        internal fun importDocumentUri(
            context: Context,
            uri: Uri,
            expectedKind: AgentFileReferenceKind = AgentFileReferenceKind.File,
        ): Resolution {
            val workspace = TerminalPrivateStorage.workspace(context.filesDir)
            val importDirectory = File(workspace, "imports/${UUID.randomUUID()}")
            var completed = false
            return try {
                val metadata = documentMetadata(context, uri)
                val displayName = safeImportName(metadata.displayName)
                if (expectedKind == AgentFileReferenceKind.Video && !displayName.isVideoPath()) {
                    return Resolution.Failure(Error.NotAVideo)
                }
                // 视频体积上限在导入前判定：导入是全量拷贝，超限再删只是白占磁盘。
                if (
                    expectedKind == AgentFileReferenceKind.Video &&
                    metadata.declaredSize > VideoFrameSampler.MAX_VIDEO_BYTES
                ) {
                    return Resolution.Failure(Error.VideoTooLarge)
                }
                if (!importDirectory.mkdirs()) return Resolution.Failure(Error.ImportFailed)
                val importedFile = File(importDirectory, displayName)
                val input = context.contentResolver.openInputStream(uri)
                    ?: return Resolution.Failure(Error.ImportFailed)
                input.use { source ->
                    importedFile.outputStream().use { destination ->
                        if (expectedKind == AgentFileReferenceKind.Video) {
                            BoundedFileCopy.copy(source, destination, VideoFrameSampler.MAX_VIDEO_BYTES)
                        } else {
                            BoundedFileCopy.copyWithStorageReserve(
                                input = source,
                                output = destination,
                                targetDirectory = importDirectory,
                                declaredBytes = metadata.declaredSize,
                            )
                        }
                    }
                }
                completed = true
                Resolution.Success(
                    AgentFileReference(
                        displayName = displayName,
                        absolutePath = importedFile.absolutePath,
                        kind = if (expectedKind == AgentFileReferenceKind.Video) {
                            AgentFileReferenceKind.Video
                        } else {
                            AgentFileReferenceKind.File
                        },
                    ),
                )
            } catch (_: BoundedFileCopy.TooLargeException) {
                Resolution.Failure(Error.VideoTooLarge)
            } catch (_: BoundedFileCopy.InsufficientStorageException) {
                Resolution.Failure(Error.InsufficientStorage)
            } catch (_: SecurityException) {
                Resolution.Failure(Error.AccessDenied)
            } catch (_: IOException) {
                Resolution.Failure(Error.ImportFailed)
            } catch (_: RuntimeException) {
                Resolution.Failure(Error.ImportFailed)
            } finally {
                if (!completed) importDirectory.deleteRecursively()
            }
        }

        private fun documentMetadata(context: Context, uri: Uri): DocumentMetadata = try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    val name = if (nameIndex >= 0 && !cursor.isNull(nameIndex)) cursor.getString(nameIndex) else null
                    val size = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else -1L
                    DocumentMetadata(name, size)
                } else {
                    DocumentMetadata(null, -1L)
                }
            } ?: DocumentMetadata(null, -1L)
        } catch (_: RuntimeException) {
            // 元数据是可选提示；实际读取授权与剩余空间在流式拷贝时实时校验。
            DocumentMetadata(null, -1L)
        }

        internal fun safeImportName(name: String?): String = name.orEmpty()
            .map { if (it == '/' || it == '\\' || it.isISOControl()) '_' else it }
            .joinToString("")
            .take(80)
            .takeUnless { it.isBlank() || it == "." || it == ".." }
            ?: "imported-file"

        fun mapPrimaryStorageDocument(authority: String?, documentId: String): String? {
            if (authority != EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY) return null
            if (documentId.hasUnsupportedControlCharacter()) return null
            val separator = documentId.indexOf(':')
            if (separator < 0 || !documentId.substring(0, separator).equals("primary", ignoreCase = true)) {
                return null
            }
            val relativePath = documentId.substring(separator + 1)
            if (
                relativePath.startsWith('/') ||
                relativePath.split('/').any { it == "." || it == ".." }
            ) {
                return null
            }
            return if (relativePath.isEmpty()) {
                SHARED_STORAGE_ROOT
            } else {
                "$SHARED_STORAGE_ROOT/$relativePath"
            }
        }

        private fun queryLocalDocumentPath(context: Context, uri: Uri): String? {
            queryDataColumn(context, uri)?.let { return it }
            if (
                uri.authority != EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY &&
                uri.authority != MEDIA_DOCUMENTS_AUTHORITY
            ) {
                return null
            }
            val mediaUri = try {
                MediaStore.getMediaUri(context, uri)
            } catch (_: RuntimeException) {
                null
            } ?: return null
            return queryDataColumn(context, mediaUri)
        }

        @Suppress("DEPRECATION")
        private fun queryDataColumn(context: Context, uri: Uri): String? = try {
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.DATA),
                null,
                null,
                null,
            )?.use { cursor ->
                val dataIndex = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                if (dataIndex >= 0 && cursor.moveToFirst() && !cursor.isNull(dataIndex)) {
                    cursor.getString(dataIndex)
                } else {
                    null
                }
            }
        } catch (_: RuntimeException) {
            // 文档提供方可以拒绝非标准列；这表示它没有可引用的本地绝对路径。
            null
        }

        private fun validationCommand(path: String): String {
            val quotedPath = shellQuote(path)
            return buildString {
                append("[ \"\$(id -u)\" = 0 ] || exit ").append(EXIT_ROOT_UNAVAILABLE).append("; ")
                append("eta_path=\$(readlink -f ").append(quotedPath).append(" 2>/dev/null) || exit ")
                append(EXIT_PATH_NOT_FOUND).append("; ")
                append("[ -n \"\$eta_path\" ] || exit ").append(EXIT_PATH_NOT_FOUND).append("; ")
                append("if [ -f \"\$eta_path\" ]; then eta_kind=").append(KIND_FILE).append("; ")
                append("elif [ -d \"\$eta_path\" ]; then eta_kind=").append(KIND_DIRECTORY).append("; ")
                append("else exit ").append(EXIT_UNSUPPORTED_TYPE).append("; fi; ")
                append("printf '%s\\n%s' \"\$eta_kind\" \"\$eta_path\"")
            }
        }

        private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

        private const val KIND_FILE = "file"
        private const val KIND_DIRECTORY = "directory"
        private const val EXIT_ROOT_UNAVAILABLE = 20
        private const val EXIT_PATH_NOT_FOUND = 21
        private const val EXIT_UNSUPPORTED_TYPE = 23
        private const val VALIDATION_TIMEOUT_MS = 5_000L
        private const val MAX_VALIDATION_OUTPUT_BYTES = 8 * 1024
    }
}
