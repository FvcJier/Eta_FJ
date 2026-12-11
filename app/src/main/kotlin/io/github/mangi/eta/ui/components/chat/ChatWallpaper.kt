package io.github.mangi.eta.ui.components.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.data.model.AppearanceSettings
import io.github.mangi.eta.data.model.ChatWallpaperStyle
import io.github.mangi.eta.data.repository.ChatWallpaperRepository
import io.github.mangi.eta.ui.app.LocalResolvedDarkMode
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal val LocalChatCardOpacity = staticCompositionLocalOf<Float?> { null }

@Composable
internal fun ChatWallpaper(appearance: AppearanceSettings, modifier: Modifier = Modifier) {
    val colors = MiuixTheme.colorScheme
    val dark = LocalResolvedDarkMode.current
    val context = LocalContext.current
    val style = appearance.chatWallpaperStyle
    val bitmap = if (style == ChatWallpaperStyle.CUSTOM) {
        val path = ChatWallpaperRepository.file(context, appearance.chatWallpaperFile)?.absolutePath.orEmpty()
        rememberChatImageBitmap(path)
    } else {
        null
    }
    val background = when (style) {
        ChatWallpaperStyle.SKY -> if (dark) listOf(Color(0xFF172941), Color(0xFF24334D))
            else listOf(Color(0xFFD9EDFC), Color(0xFFE8E4F8))
        ChatWallpaperStyle.SAGE -> if (dark) listOf(Color(0xFF172F2B), Color(0xFF272E27))
            else listOf(Color(0xFFD9ECE1), Color(0xFFF0EAD9))
        else -> listOf(colors.surfaceContainer, colors.surfaceContainer)
    }
    Box(modifier.background(Brush.linearGradient(background))) {
        if (bitmap != null) {
            val radius = appearance.chatWallpaperBlur.dp
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize().blur(radius, BlurredEdgeTreatment.Rectangle),
            )
            Box(Modifier.matchParentSize().background(colors.surface.copy(alpha = if (dark) 0.48f else 0.36f)))
        }
    }
}
