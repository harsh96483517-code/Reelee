@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
package com.reelvault.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.ui.*

object Mono { var dark by mutableStateOf(true) }
val LocalHaze = compositionLocalOf<Any?> { null }
val LocalDark = compositionLocalOf { true }

fun Modifier.glass(shape: Shape, strong: Boolean = false): Modifier =
    clip(shape).background(Color.Gray.copy(alpha = if (strong) 0.32f else 0.2f)).border(0.7.dp, Color.White.copy(alpha = 0.3f), shape)

fun Modifier.bounceClick(onClick: () -> Unit): Modifier = clickable(onClick = onClick)

@Composable
fun GlassIconButton(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 40.dp, tint: Color = Color.Unspecified, onLongClick: (() -> Unit)? = null) {
    GlasmioIconButton(onClick, modifier.size(size), sampleBackdrop = false, onLongClick = onLongClick) {
        Icon(icon, label, Modifier.size(size / 2), tint = if (tint == Color.Unspecified) LocalContentColor.current else tint)
    }
}

@Composable
fun GlassChip(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, selected: Boolean = false) {
    GlasmioButton(onClick, modifier, sampleBackdrop = false) {
        if (icon != null) Icon(icon, null, Modifier.size(16.dp))
        Text((if (selected) "✓ " else "") + text, fontSize = 13.sp)
    }
}

@Composable
fun GradientButton(text: String, icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier) = GlassChip(text, onClick, modifier, icon)

@Composable
fun GlassMenu(expanded: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) =
    DropdownMenu(expanded, onDismiss, content = content)

@Composable
fun Thumb(uri: String, modifier: Modifier, scale: ContentScale) = AsyncImage(uri, null, modifier, contentScale = scale)

@Composable
fun Avatar(path: String, name: String, size: Dp) =
    Box(Modifier.size(size).glass(CircleShape, true), contentAlignment = Alignment.Center) {
        Text(name.take(1).uppercase().ifBlank { "R" })
    }

@Composable
fun AppBackground() = Box(Modifier.fillMaxSize().background(GlasmioTheme.colors.groupedBackground))

@Composable
fun LogoMark(size: Dp) = Image(painterResource(R.drawable.ic_logo_mark), null, Modifier.size(size))

@Composable
fun EmptyState(icon: ImageVector, title: String, sub: String) =
    Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, Modifier.size(48.dp)); Text(title); Text(sub, fontSize = 12.sp)
    }

@Composable
fun VideoGrid(list: List<VideoEntity>, state: LazyGridState, bottomPad: Dp, selected: List<String>, onToggle: (String) -> Unit, onClick: (Int) -> Unit) {
    LazyVerticalGrid(GridCells.Fixed(3), state = state, contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, bottomPad),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(list.size, key = { list[it].uri }) { i ->
            val v = list[i]
            Box(Modifier.aspectRatio(0.6f).clip(GlasmioTheme.shapes.small).combinedClickable(onLongClick = { onToggle(v.uri) }) { onClick(i) }) {
                Thumb(v.uri, Modifier.fillMaxSize(), ContentScale.Crop)
                Text(fmtDur(v.durationMs), Modifier.align(Alignment.BottomEnd).padding(6.dp), color = Color.White, fontSize = 11.sp)
                if (v.uri in selected) Icon(Icons.Rounded.CheckCircle, "Selected", Modifier.align(Alignment.TopEnd).padding(6.dp), tint = Color.White)
            }
        }
    }
}
