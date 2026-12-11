package io.github.mangi.eta.ui.screens.settings

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.AppearanceSettings
import io.github.mangi.eta.data.model.ChatWallpaperStyle
import io.github.mangi.eta.data.model.MAX_CHAT_WALLPAPER_BLUR
import io.github.mangi.eta.data.model.MIN_CHAT_CARD_OPACITY
import io.github.mangi.eta.data.repository.ChatWallpaperRepository
import io.github.mangi.eta.ui.components.chat.ChatWallpaper
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ChatWallpaperSettings(
    appearance: AppearanceSettings,
    update: ((AppearanceSettings) -> AppearanceSettings) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && !importing) {
            importing = true
            scope.launch {
                try {
                    ChatWallpaperRepository.setFromUri(context, uri)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Toast.makeText(context, R.string.chat_wallpaper_import_failed, Toast.LENGTH_SHORT).show()
                } finally {
                    importing = false
                }
            }
        }
    }
    val pickImage = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    val styles = ChatWallpaperStyle.entries
    val labels = listOf(
        stringResource(R.string.chat_wallpaper_disabled),
        stringResource(R.string.chat_wallpaper_solid),
        stringResource(R.string.chat_wallpaper_sky),
        stringResource(R.string.chat_wallpaper_sage),
        stringResource(R.string.chat_wallpaper_custom),
    )
    var blur by remember(appearance.chatWallpaperBlur) { mutableFloatStateOf(appearance.chatWallpaperBlur.toFloat()) }
    var opacity by remember(appearance.chatCardOpacity) { mutableFloatStateOf(appearance.chatCardOpacity.toFloat()) }

    SmallTitle(text = stringResource(R.string.chat_wallpaper_title))
    SettingsGroupCard {
        GlassDropdownPreference(
            title = stringResource(R.string.chat_wallpaper_background),
            items = labels,
            selectedIndex = appearance.chatWallpaperStyle.ordinal,
            backdrop = currentGlassOverlayBackdrop(),
            enabled = !importing,
            onSelectedIndexChange = { index ->
                val style = styles[index]
                if (style == ChatWallpaperStyle.CUSTOM && appearance.chatWallpaperFile.isBlank()) {
                    pickImage()
                } else {
                    update { it.copy(chatWallpaperStyle = style) }
                }
            },
        )
        if (appearance.chatWallpaperStyle == ChatWallpaperStyle.CUSTOM) {
            ArrowPreference(
                title = stringResource(R.string.chat_wallpaper_change_image),
                enabled = !importing,
                onClick = pickImage,
            )
        }
        if (appearance.chatWallpaperStyle != ChatWallpaperStyle.NONE) {
            ChatWallpaper(
                appearance.copy(chatWallpaperBlur = blur.roundToInt()),
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                    .height(96.dp).clip(RoundedCornerShape(12.dp)),
            )
            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text(
                    stringResource(R.string.chat_wallpaper_blur, blur.roundToInt()),
                    style = MiuixTheme.textStyles.body2,
                )
                Slider(
                    value = blur,
                    onValueChange = { blur = it },
                    valueRange = 0f..MAX_CHAT_WALLPAPER_BLUR.toFloat(),
                    onValueChangeFinished = { update { it.copy(chatWallpaperBlur = blur.roundToInt()) } },
                )
                Text(
                    stringResource(R.string.chat_wallpaper_opacity, opacity.roundToInt()),
                    style = MiuixTheme.textStyles.body2,
                )
                Slider(
                    value = opacity,
                    onValueChange = { opacity = it },
                    valueRange = MIN_CHAT_CARD_OPACITY.toFloat()..100f,
                    onValueChangeFinished = { update { it.copy(chatCardOpacity = opacity.roundToInt()) } },
                )
            }
        }
    }
}
