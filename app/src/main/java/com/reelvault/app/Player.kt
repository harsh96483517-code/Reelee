package com.reelvault.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.Player as Media
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import io.github.neoruaa.glasmio.ui.GlasmioButton

@Composable
fun Player(vm: MainVm, req: PlayRequest, close: () -> Unit) {
    val ctx = LocalContext.current
    val prefs by vm.prefs.collectAsState()
    val all by vm.allRaw.collectAsState()
    val pager = rememberPagerState(initialPage = req.start) { req.uris.size }
    val player = remember { ExoPlayer.Builder(ctx).build() }
    var current by remember { mutableStateOf<String?>(null) }
    fun save() { current?.let { vm.savePosition(it, player.currentPosition, player.duration) } }

    BackHandler(onBack = close)
    DisposableEffect(Unit) { onDispose { save(); player.release() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { save(); player.pause() }
    LaunchedEffect(pager.settledPage) {
        save()
        val uri = req.uris[pager.settledPage]
        current = uri
        val at = if (prefs.remember) all.firstOrNull { it.uri == uri }?.positionMs ?: 0L else 0L
        player.setMediaItem(MediaItem.fromUri(uri), at)
        player.repeatMode = if (prefs.loop) Media.REPEAT_MODE_ONE else Media.REPEAT_MODE_OFF
        player.setPlaybackSpeed(prefs.speed)
        player.prepare()
        player.play()
        vm.setLast(uri)
    }

    VerticalPager(pager, Modifier.fillMaxSize().background(Color.Black)) { page ->
        val uri = req.uris[page]
        val video = all.firstOrNull { it.uri == uri }
        Box(Modifier.fillMaxSize().clickable { if (player.isPlaying) player.pause() else player.play() }) {
            if (page == pager.settledPage) AndroidView(
                factory = { PlayerView(it).apply { useController = false; this.player = player } },
                modifier = Modifier.fillMaxSize(),
            )
            Column(Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.End) {
                GlasmioButton({ vm.toggleLike(uri) }) { Text(if (video?.liked == true) "Liked" else "Like") }
                GlasmioButton({ vm.toggleFavorite(uri) }) { Text(if (video?.favorite == true) "Saved" else "Save") }
                GlasmioButton(close) { Text("Close") }
            }
        }
    }
}
