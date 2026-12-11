package io.github.mangi.eta.ui.components.chat

import io.github.mangi.eta.ui.components.rememberSymbolVector
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Camera1
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.File
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.icon.symbol.Image
import top.yukonga.miuix.kmp.icon.symbol.Video
import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.mangi.eta.R
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.color
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.model.PendingImageUi
import java.io.File as LocalFile
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.glass.glassPanel
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.material.GlassDefaults
import top.yukonga.miuix.kmp.material.GlassEdgeStrokes
import top.yukonga.miuix.kmp.material.GlassMaterials
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme

private const val AttachmentColumns = 5
private const val RecentPhotoLimit = 25
private val attachmentColumnGap = 4.dp
private val attachmentColumnSpacing = Arrangement.spacedBy(attachmentColumnGap)
private val attachmentVerticalSpacing = 10.dp
private val attachmentTrayCornerRadius = 20.dp
private val attachmentTrayShape = GlassShape(attachmentTrayCornerRadius)
private val attachmentTileShape = RoundedCornerShape(12.dp)
private val recentThumbnailDispatcher = Dispatchers.IO.limitedParallelism(2)

private data class RecentAttachmentPhoto(val uri: Uri, val name: String)

@Composable
internal fun ChatAttachmentTray(
    visible: Boolean,
    pendingImages: List<PendingImageUi>,
    glassBackdrop: Backdrop?,
    onDismiss: () -> Unit,
    onAttachImage: (String) -> Unit,
    onRemoveImage: (String) -> Unit,
    onAttachFiles: (List<String>) -> Unit,
    onAttachFolder: (String) -> Unit,
    onAttachFilePath: (String) -> Unit,
) {
    val context = LocalContext.current
    // 视频入口的可用性直接读开关，不给调用方加参数：AgentChatInputBar 由多域共用，改签名会外溢。
    val videoInputEnabled = remember { Prefs.isEnabled(Prefs.Keys.AGENT_VIDEO_INPUT_ENABLED) }
    var refreshPhotos by remember { mutableIntStateOf(0) }
    var showPathDialog by rememberSaveable { mutableStateOf(false) }
    val pathInput = rememberTextFieldState()
    var captureUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    var photos by remember { mutableStateOf<List<RecentAttachmentPhoto>>(emptyList()) }
    var canBrowseRecent by remember { mutableStateOf(false) }
    var partialPhotoAccess by remember { mutableStateOf(false) }
    var queriedPhotoRefresh by remember { mutableIntStateOf(-1) }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        uris.forEach { uri ->
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            onAttachImage(uri.toString())
        }
    }
    // 系统 Photo Picker 的 VideoOnly：用户不必先在图库里找视频，也不额外申请读取权限。
    // 选中的视频走与文件相同的 onAttachFiles 回调，由 AgentAttachmentController 按扩展名分流。
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        uris.forEach { uri ->
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        onAttachFiles(uris.map(Uri::toString))
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) onAttachFiles(uris.map(Uri::toString))
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) onAttachFolder(uri.toString())
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val uri = captureUri
        captureUri = null
        if (uri != null) {
            if (success) onAttachImage(uri.toString())
            else runCatching { context.contentResolver.delete(uri, null, null) }
        }
    }
    val photoPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refreshPhotos++
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refreshPhotos++ }
    LaunchedEffect(visible, refreshPhotos) {
        if (!visible) return@LaunchedEffect
        val fullAccess = context.hasPhotoPermission(Manifest.permission.READ_MEDIA_IMAGES)
        val partialAccess = context.hasPhotoPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        val existingStorageAccess = Environment.isExternalStorageManager()
        if (queriedPhotoRefresh != refreshPhotos || !(fullAccess || partialAccess || existingStorageAccess)) {
            photos = emptyList()
        }
        canBrowseRecent = fullAccess || partialAccess || existingStorageAccess
        partialPhotoAccess = !fullAccess && partialAccess && !existingStorageAccess
        if (canBrowseRecent) {
            photos = withContext(Dispatchers.IO) { queryRecentAttachmentPhotos(context.contentResolver) }
        }
        if (!fullAccess && !partialAccess && photos.isEmpty()) canBrowseRecent = false
        queriedPhotoRefresh = refreshPhotos
    }

    BackHandler(enabled = visible && !showPathDialog, onBack = onDismiss)
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(180)) + expandVertically(
            animationSpec = spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow),
            expandFrom = Alignment.Bottom,
        ),
        exit = fadeOut(tween(120)) + shrinkVertically(
            animationSpec = spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMedium),
            shrinkTowards = Alignment.Bottom,
        ),
    ) {
        val colors = MiuixTheme.colorScheme
        val dark = colors.surface.luminance() < 0.5f
        Column(
            modifier = Modifier
                .padding(top = 5.dp)
                .fillMaxWidth()
                .glassPanel(
                    backdrop = glassBackdrop,
                    shape = attachmentTrayShape,
                    style = GlassDefaults.style(dark),
                    material = GlassMaterials.puredThinGlass(dark),
                    stroke = GlassEdgeStrokes.forTheme(dark, GlassEdgeStrokes.SmallLight, GlassEdgeStrokes.SmallDark),
                    shading = false,
                    fallback = Modifier
                        .squircleSurface(color = colors.surfaceContainer, cornerRadius = attachmentTrayCornerRadius)
                        .squircleBorder(0.5.dp, colors.outline.copy(alpha = 0.65f), attachmentTrayCornerRadius),
                )
                .padding(horizontal = 7.dp, vertical = attachmentVerticalSpacing),
            verticalArrangement = Arrangement.spacedBy(attachmentVerticalSpacing),
        ) {
            if (photos.isNotEmpty() || !canBrowseRecent || partialPhotoAccess) {
                RecentAttachmentStrip(
                    photos = photos,
                    pendingImages = pendingImages,
                    permissionLabel = when {
                        partialPhotoAccess -> R.string.attachment_choose_more_recent
                        !canBrowseRecent -> R.string.attachment_show_recent
                        else -> null
                    },
                    enabled = visible,
                    onAttachImage = onAttachImage,
                    onRemoveImage = onRemoveImage,
                    onRequestPermission = {
                        photoPermission.launch(
                            arrayOf(
                                Manifest.permission.READ_MEDIA_IMAGES,
                                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
                            ),
                        )
                    }
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = attachmentColumnSpacing) {
                AttachmentTrayAction(R.string.attachment_camera, rememberSymbolVector(MiuixIcons.Symbol.Camera1), visible, Modifier.weight(1f)) {
                    if (captureUri == null) {
                        onDismiss()
                        captureUri = runCatching { createChatCaptureUri(context) }.getOrNull()
                        val uri = captureUri
                        val launched = uri != null && runCatching { camera.launch(uri) }.isSuccess
                        if (!launched) {
                            captureUri = null
                            uri?.let { runCatching { context.contentResolver.delete(it, null, null) } }
                            Toast.makeText(context, R.string.attachment_camera_unavailable, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                AttachmentTrayAction(R.string.attachment_image, rememberSymbolVector(MiuixIcons.Symbol.Image), visible, Modifier.weight(1f)) {
                    onDismiss()
                    photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
                if (videoInputEnabled) {
                    AttachmentTrayAction(
                        R.string.attachment_video,
                        rememberSymbolVector(MiuixIcons.Symbol.Video),
                        visible,
                        Modifier.weight(1f),
                    ) {
                        onDismiss()
                        videoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                    }
                }
                AttachmentTrayAction(R.string.attachment_file, rememberSymbolVector(MiuixIcons.Symbol.File), visible, Modifier.weight(1f)) {
                    onDismiss()
                    filePicker.launch(arrayOf("*/*"))
                }
                AttachmentTrayAction(R.string.attachment_folder, rememberSymbolVector(MiuixIcons.Symbol.Folder), visible, Modifier.weight(1f)) {
                    onDismiss()
                    folderPicker.launch(null)
                }
                AttachmentTrayAction(R.string.attachment_path, rememberSymbolVector(MiuixIcons.Symbol.Edit), visible, Modifier.weight(1f)) {
                    onDismiss()
                    pathInput.clearText()
                    showPathDialog = true
                }
            }
        }
    }

    GlassDialog(
        show = showPathDialog,
        backdrop = currentGlassOverlayBackdrop() ?: glassBackdrop,
        title = stringResource(R.string.ui_input_file_path_36d474),
        summary = stringResource(R.string.ui_supports_files_and_folders_under_internal_storage_or_520786),
        onDismissRequest = { showPathDialog = false },
    ) {
        Column {
            GlassTextField(
                state = pathInput,
                lineLimits = TextFieldLineLimits.SingleLine,
                label = stringResource(R.string.ui_absolute_path_9ac6fc),
                useLabelAsPlaceholder = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            DialogActions(
                confirmText = stringResource(R.string.attachment_add),
                confirmEnabled = pathInput.text.toString().trim().startsWith('/'),
                onCancel = { showPathDialog = false },
                onConfirm = {
                    val path = pathInput.text.toString().trim()
                    showPathDialog = false
                    onAttachFilePath(path)
                },
                modifier = Modifier.padding(top = 16.dp),
            )
        }
    }
}

@Composable
private fun RecentAttachmentStrip(
    photos: List<RecentAttachmentPhoto>,
    pendingImages: List<PendingImageUi>,
    permissionLabel: Int?,
    enabled: Boolean,
    onAttachImage: (String) -> Unit,
    onRemoveImage: (String) -> Unit,
    onRequestPermission: () -> Unit,
) {
    if (photos.isEmpty()) {
        if (permissionLabel != null) {
            AttachmentTrayAction(permissionLabel, rememberSymbolVector(MiuixIcons.Symbol.Add), enabled, Modifier.fillMaxWidth(), onRequestPermission)
        }
        return
    }

    val selected = remember(pendingImages) {
        pendingImages.mapIndexedNotNull { index, image ->
            image.sourceUri?.let { it to IndexedValue(index, image.id) }
        }.toMap()
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val columnWidths = remember(constraints.maxWidth, density) {
            with(density) {
                val tilePixels = (constraints.maxWidth - attachmentColumnGap.roundToPx() * (AttachmentColumns - 1))
                    .coerceAtLeast(0)
                val roundedWidth = (tilePixels.toFloat() / AttachmentColumns).roundToInt()
                // The weighted action Row assigns rounding error to its first columns.
                val remainder = tilePixels - roundedWidth * AttachmentColumns
                List(AttachmentColumns) { column ->
                    val adjustment = if (column < abs(remainder)) remainder.sign else 0
                    (roundedWidth + adjustment).toDp()
                }
            }
        }
        LazyRow(horizontalArrangement = attachmentColumnSpacing, userScrollEnabled = enabled) {
            itemsIndexed(photos, key = { _, photo -> photo.uri.toString() }) { index, photo ->
                val source = photo.uri.toString()
                RecentAttachmentTile(
                    photo = photo,
                    order = selected[source]?.let { it.index + 1 },
                    enabled = enabled,
                    modifier = Modifier.width(columnWidths[index % AttachmentColumns]).aspectRatio(1f),
                    onToggle = {
                        val id = selected[source]?.value
                        if (id == null) onAttachImage(source)
                        else onRemoveImage(id)
                    },
                )
            }
            if (permissionLabel != null) {
                item("permissions") {
                    AttachmentTrayAction(
                        permissionLabel,
                        rememberSymbolVector(MiuixIcons.Symbol.Add),
                        enabled,
                        Modifier.width(columnWidths[photos.size % AttachmentColumns]).aspectRatio(1f),
                        onRequestPermission,
                    )
                }
            }
        }
    }
}

@Composable
private fun AttachmentTrayAction(
    label: Int,
    icon: ImageVector,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    // The tray samples the backdrop once. Each tile adds a static translucent tint and rim.
    val frost = Brush.verticalGradient(
        if (dark) {
            listOf(Color.White.copy(alpha = 0.12f), Color.White.copy(alpha = 0.045f))
        } else {
            listOf(Color.White.copy(alpha = 0.72f), colors.onSurface.copy(alpha = 0.045f))
        },
    )
    Column(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(attachmentTileShape)
            .background(frost)
            .border(0.5.dp, colors.outline.copy(alpha = if (dark) 0.47f else 0.68f), attachmentTileShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = colors.onSurface)
        Text(
            stringResource(label),
            style = MiuixTheme.textStyles.footnote1.copy(fontSize = 11.sp, lineHeight = 13.sp),
            color = colors.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RecentAttachmentTile(
    photo: RecentAttachmentPhoto,
    order: Int?,
    enabled: Boolean,
    modifier: Modifier,
    onToggle: () -> Unit,
) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(null, photo.uri) {
        value = withContext(recentThumbnailDispatcher) {
            runCatching {
                context.contentResolver.loadThumbnail(photo.uri, Size(224, 224), null).asImageBitmap()
            }.getOrNull()
        }
    }
    val colors = MiuixTheme.colorScheme
    val selected = order != null
    Box(
        modifier = modifier
            .clip(attachmentTileShape)
            .background(colors.surfaceContainerHigh)
            .semantics { contentDescription = photo.name }
            .toggleable(selected, enabled = enabled, role = Role.Checkbox, onValueChange = { onToggle() }),
    ) {
        bitmap?.let {
            Image(it, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        Box(
            Modifier.fillMaxSize().border(
                width = if (selected) 2.dp else 0.5.dp,
                color = if (selected) colors.primary else colors.outline,
                shape = attachmentTileShape,
            ),
        )
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(4.dp)
                .size(17.dp)
                .clip(CircleShape)
                .background(if (selected) colors.primary else Color.Black.copy(alpha = 0.35f))
                .border(1.dp, if (selected) colors.primary else Color.White, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (order != null) Text(order.toString(), fontSize = 10.sp, color = colors.onPrimary)
        }
    }
}

private fun Context.hasPhotoPermission(permission: String): Boolean =
    checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

private fun queryRecentAttachmentPhotos(resolver: ContentResolver): List<RecentAttachmentPhoto> {
    val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val projection = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME)
    val query = Bundle().apply {
        // Give both columns an explicit direction. The structured sort can apply DESC only to the final column.
        putString(
            ContentResolver.QUERY_ARG_SQL_SORT_ORDER,
            "${MediaStore.Images.Media.DATE_ADDED} DESC, ${MediaStore.Images.Media._ID} DESC",
        )
        putInt(ContentResolver.QUERY_ARG_LIMIT, RecentPhotoLimit)
    }
    return runCatching {
        buildList {
            resolver.query(collection, projection, query, null)?.use { cursor ->
                while (size < RecentPhotoLimit && cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    add(RecentAttachmentPhoto(ContentUris.withAppendedId(collection, id), cursor.getString(1).orEmpty()))
                }
            }
        }
    }.getOrDefault(emptyList())
}

private fun createChatCaptureUri(context: Context): Uri {
    val directory = LocalFile(context.cacheDir, "chat_captures").apply { mkdirs() }
    val capture = LocalFile.createTempFile("eta-camera-", ".jpg", directory)
    return try {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", capture)
    } catch (exception: IllegalArgumentException) {
        capture.delete()
        throw exception
    }
}
