package com.reelvault.app

import android.content.Context
import android.provider.Settings
import android.view.Window
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.BrightnessLow
import androidx.compose.material.icons.rounded.BrightnessMedium
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** Window-level brightness only (never touches the system setting). -1 = untouched. */
fun windowBrightness(window: Window, ctx: Context): Float {
    val w = window.attributes.screenBrightness
    if (w >= 0f) return w
    return runCatching { Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f }.getOrDefault(0.5f)
}

fun resetWindowBrightness(window: Window) {
    window.attributes = window.attributes.also { it.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
}

/**
 * Left-side swipe zone: up = brighter, down = darker. It only covers the left ~30% between the top bar and the
 * bottom controls, so the reels swipe (right side), the seek bar, the rail buttons and taps are never affected.
 * Taps and double-taps fall through to the player underneath.
 */
@Composable
internal fun BrightnessZone(st: PlayerState, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val target = if (st.briTarget >= 0f) st.briTarget else 0f
    val animated by animateFloatAsState(target, tween(110), label = "bri")
    LaunchedEffect(animated, st.briTarget) { if (st.briTarget >= 0f) st.window?.let { w -> w.attributes = w.attributes.also { a -> a.screenBrightness = animated.coerceIn(0.01f, 1f) } } }
    LaunchedEffect(st.draggingBri, st.showBri) { if (!st.draggingBri && st.showBri) { delay(900); st.showBri = false } }

    Box(
        modifier.fillMaxWidth(0.30f).fillMaxHeight(0.5f).pointerInput(Unit) {
            detectVerticalDragGestures(
                onDragStart = {
                    if (st.briTarget < 0f) st.briTarget = st.window?.let { windowBrightness(it, ctx) } ?: 0.5f
                    st.draggingBri = true; st.showBri = true
                },
                onDragEnd = { st.draggingBri = false },
                onDragCancel = { st.draggingBri = false },
            ) { change, dy ->
                change.consume()
                st.briTarget = (st.briTarget - dy / (size.height * 0.9f)).coerceIn(0.01f, 1f)
                st.showBri = true
            }
        },
    )
}

@Composable
internal fun BrightnessIndicator(st: PlayerState, modifier: Modifier = Modifier) {
    AnimatedVisibility(st.showBri && st.briTarget >= 0f, modifier, enter = fadeIn(tween(120)), exit = fadeOut(tween(260))) {
        val level = st.briTarget.coerceIn(0f, 1f)
        Column(
            Modifier.padding(start = 20.dp).width(60.dp).glass(RoundedCornerShape(30.dp), strong = true).padding(vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(if (level > 0.66f) Icons.Rounded.BrightnessHigh else if (level > 0.33f) Icons.Rounded.BrightnessMedium else Icons.Rounded.BrightnessLow,
                "Brightness", tint = Color.White, modifier = Modifier.size(24.dp))
            Box(Modifier.width(6.dp).height(110.dp).clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = 0.28f))) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(level).background(Color.White))
            }
            Text("${(level * 100).roundToInt()}%", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
