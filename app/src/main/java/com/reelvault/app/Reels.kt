package com.reelvault.app

import android.content.ClipData
import android.content.Intent
import android.content.pm.ActivityInfo
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color as AColor
import android.os.Build
import android.os.PowerManager
import android.view.View
import android.view.Window
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.media3.common.text.CueGroup
import androidx.media3.common.Tracks
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Path
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

internal class PlayerState(val player: ExoPlayer) {
    var pos by mutableLongStateOf(0L)
    var dur by mutableLongStateOf(0L)
    var playing by mutableStateOf(true)
    var paused by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var speed by mutableFloatStateOf(1f)
    var volume by mutableFloatStateOf(1f)
    var lastVolume by mutableFloatStateOf(1f)
    var loop by mutableStateOf(true)
    var full by mutableStateOf(false)
    var showVol by mutableStateOf(false)
    var fill by mutableStateOf(true)      // fill the screen (zoom) for portrait videos
    var portrait by mutableStateOf(true)
    var onEnded: () -> Unit = {}

    // subtitles
    var cue by mutableStateOf("")
    var tracks by mutableStateOf<List<TrackOpt>>(emptyList())
    var subLabel by mutableStateOf<String?>(null)
    var subMsg by mutableStateOf<String?>(null)
    var showSubs by mutableStateOf(false)

    // gesture brightness (window level; -1 = untouched)
    var window: Window? = null
    var briTarget by mutableFloatStateOf(-1f)
    var showBri by mutableStateOf(false)
    var draggingBri by mutableStateOf(false)

    // picture-in-picture
    var videoW by mutableIntStateOf(0)
    var videoH by mutableIntStateOf(0)
    var onPip: () -> Unit = {}

    /** Sound on/off for the playing reel, remembering the level to come back to. */
    fun toggleMute() {
        if (volume > 0f) { lastVolume = volume; volume = 0f } else { volume = if (lastVolume > 0f) lastVolume else 1f }
        player.volume = volume
    }

    fun toggle() {
        if (player.isPlaying) { player.pause(); paused = true } else { player.play(); paused = false }
    }
}

@OptIn(ExperimentalFoundationApi::class, UnstableApi::class)
@Composable
fun ReelsScreen(vm: MainVm, req: PlayRequest, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val activity = ctx as ComponentActivity
    val view = LocalView.current
    val prefs by vm.prefs.collectAsState()
    val all by vm.allRaw.collectAsState()
    val byUri = remember(all) { all.associateBy { it.uri } }
    val uris = req.uris
    if (uris.isEmpty()) { LaunchedEffect(Unit) { onClose() }; return }
    val scope = rememberCoroutineScope()
    val prevDark = remember { Mono.dark }
    Mono.dark = true
    DisposableEffect(Unit) { onDispose { Mono.dark = prevDark } }

    // The ONE shared player (also owned by the MediaSession service, so it survives minimizing / PiP).
    val player = remember { PlayerHub.player(ctx) }
    val st = remember { PlayerState(player) }
    // Coming back to a session that kept playing in the background: re-attach instead of reloading.
    val resume = remember { PlayerHub.isLoaded(uris) }
    val startPage = remember { if (resume) player.currentMediaItemIndex.coerceIn(0, uris.lastIndex) else req.start.coerceIn(0, uris.lastIndex) }
    val pager = rememberPagerState(initialPage = startPage) { uris.size }
    var cur by remember { mutableIntStateOf(startPage) }
    val subOn = rememberUpdatedState(prefs.subOn)

    fun resumePos(uri: String): Long {
        val e = byUri[uri] ?: return 0L
        return if (prefs.remember && e.positionMs > 2000 && e.positionMs < e.durationMs - 3000) e.positionMs else 0L
    }

    /** Explicit close (back / hide): stop the sound, remove the notification, release the service. */
    val close: () -> Unit = {
        vm.savePosition(uris[cur], player.currentPosition, player.duration)
        PlayerHub.stopAndClear(ctx)
        onClose()
    }

    // Listeners + immersive mode
    DisposableEffect(Unit) {
        PlayerHub.active = req
        st.window = activity.window
        st.speed = prefs.speed
        if (resume) {
            st.loop = player.repeatMode == Player.REPEAT_MODE_ONE
            st.speed = player.playbackParameters.speed
            st.volume = player.volume
            st.paused = !player.playWhenReady
            st.playing = player.isPlaying
        } else {
            st.loop = prefs.loop && !req.autoNext
            player.repeatMode = if (st.loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            st.volume = 1f; player.volume = 1f
        }
        PlayerHub.setVideoEnabled(true)
        Subs.setEnabled(player, prefs.subOn)
        PlaybackLink.connect(ctx)               // binds PlaybackService -> media notification while playing

        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { st.playing = isPlaying }
            // Also fires for notification / PiP / Bluetooth / audio-focus pauses, so the UI always matches.
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { st.paused = !playWhenReady }
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    st.portrait = videoSize.width <= videoSize.height
                    st.videoW = (videoSize.width * videoSize.pixelWidthHeightRatio).toInt().coerceAtLeast(1)
                    st.videoH = videoSize.height
                }
            }
            override fun onPlayerError(error: PlaybackException) { st.error = "This video can't be played on this device." }
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) st.onEnded() }
            override fun onCues(cueGroup: CueGroup) {
                st.cue = cueGroup.cues.mapNotNull { it.text?.toString()?.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
            }
            override fun onTracksChanged(tracks: Tracks) {
                val opts = Subs.textTracks(tracks)
                st.tracks = opts
                if (subOn.value && opts.isNotEmpty() && opts.none { it.selected }) {
                    Subs.select(player, opts.firstOrNull { it.label == st.subLabel } ?: opts.first())
                }
            }
            // Next / Previous from the notification, lock screen or headset: keep the pager in step.
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) return
                val idx = player.currentMediaItemIndex
                if (idx != cur && idx in uris.indices) {
                    vm.savePosition(uris[cur], st.pos, st.dur)
                    cur = idx; st.error = null; st.cue = ""
                    vm.setLast(uris[idx])
                    scope.launch {
                        val sf = Subs.find(ctx, uris[idx], byUri[uris[idx]]?.name)
                        st.subLabel = sf?.label; st.subMsg = null
                        Subs.applyToCurrent(player, idx, sf, onlyIfMissing = true)
                    }
                    scope.launch { pager.animateScrollToPage(idx) }
                }
            }
        }
        player.addListener(listener)

        val controller = WindowCompat.getInsetsController(activity.window, view)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            vm.savePosition(uris[cur], player.currentPosition, player.duration)
            player.removeListener(listener)
            // Never released here: the player belongs to PlayerHub. Only a locked app stops its sound.
            if (AppLock.locked) player.pause()
            resetWindowBrightness(activity.window)
            st.briTarget = -1f
            PipHub.clear(activity)
            controller.show(WindowInsetsCompat.Type.systemBars())
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // Load the playlist (the first video's subtitle is attached up front, so there is no restart).
    LaunchedEffect(Unit) {
        if (resume) return@LaunchedEffect
        val first = uris[startPage]
        val sf = Subs.find(ctx, first, byUri[first]?.name)
        st.subLabel = sf?.label
        val items = uris.mapIndexed { i, u ->
            val m = PlayerHub.mediaItem(u, byUri[u], prefs.name.ifBlank { prefs.handle })
            if (i == startPage && sf != null) with(Subs) { m.withSub(sf) } else m
        }
        player.setMediaItems(items, startPage, resumePos(first))
        PlayerHub.loaded = uris
        player.setPlaybackSpeed(st.speed)
        player.prepare()
        player.playWhenReady = true
        vm.setLast(first)
    }
    if (resume) LaunchedEffect(Unit) {
        val u = uris[cur]
        val sf = Subs.find(ctx, u, byUri[u]?.name)
        st.subLabel = sf?.label
    }

    st.onEnded = { if (cur + 1 < uris.size) scope.launch { pager.animateScrollToPage(cur + 1) } }
    st.onPip = { PipHub.enter(activity, st.playing, st.videoW, st.videoH) }

    // Subtitles on/off (pref) -> text renderer
    LaunchedEffect(prefs.subOn) { Subs.setEnabled(player, prefs.subOn) }

    // Picture-in-picture: aspect ratio, play/pause action, auto-enter on Home (Android 12+)
    DisposableEffect(Unit) { PipHub.enabled = true; onDispose { PipHub.enabled = false } }
    LaunchedEffect(st.playing, st.videoW, st.videoH, prefs.autoPip) {
        PipHub.autoPip = prefs.autoPip
        PipHub.update(activity, st.playing, st.videoW, st.videoH)
    }

    // Android 13+: ask once for the notification permission used by the media notification.
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 && prefs.bgAudio &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            val sp = ctx.getSharedPreferences("rv", Context.MODE_PRIVATE)
            if (!sp.getBoolean("notif_asked", false)) {
                sp.edit().putBoolean("notif_asked", true).apply()
                AppLock.bypass(); notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    // Manual subtitle file (SRT / ASS / SSA / VTT) from device storage
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val name = Subs.displayName(ctx, uri) ?: "subtitle"
            try {
                val sf = Subs.import(ctx, uris[cur], uri, name)
                st.subLabel = sf.label; st.subMsg = null
                Subs.applyToCurrent(player, cur, sf, onlyIfMissing = false)
                vm.setPref { it[K.subOn] = true }
                Subs.setEnabled(player, true)
            } catch (e: Exception) {
                st.subMsg = e.message ?: "Couldn't load that subtitle file."
            }
        }
    }

    // Minimized / screen locked / another app: keep the sound (background audio), drop the video decoding.
    // If the PiP window itself was dismissed (screen still on), the user is done with it: pause.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        val interactive = (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
        when {
            activity.isInPictureInPictureMode && interactive -> player.pause()
            !prefs.bgAudio -> player.pause()
            else -> PlayerHub.setVideoEnabled(false)
        }
        st.paused = !player.playWhenReady
    }
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        PlayerHub.setVideoEnabled(true)
        st.paused = !player.playWhenReady
    }

    // Swipe navigation
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.drop(1).collect { page ->
            if (page != cur) {
                vm.savePosition(uris[cur], player.currentPosition, player.duration)
                cur = page
                st.error = null
                st.paused = false
                st.cue = ""
                val sf = Subs.find(ctx, uris[page], byUri[uris[page]]?.name)
                st.subLabel = sf?.label; st.subMsg = null
                Subs.attachUpcoming(player, page, sf)
                player.seekTo(page, resumePos(uris[page]))
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.play()
                vm.setLast(uris[page])
            }
        }
    }
    // Progress ticker
    LaunchedEffect(player) {
        while (true) {
            st.pos = player.currentPosition
            st.dur = player.duration.takeIf { it > 0 } ?: 0L
            delay(if (st.playing) 250 else 600)
        }
    }
    LaunchedEffect(st.full) {
        activity.requestedOrientation =
            if (st.full) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
    BackHandler { if (st.full) st.full = false else close() }
    BackHandler(enabled = st.showSubs) { st.showSubs = false }

    CompositionLocalProvider(LocalHaze provides null, LocalDark provides true) {
        MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(onSurface = Color.White, surface = Color(0xFF1C1C1C), surfaceContainer = Color(0xFF1C1C1C))) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            VerticalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 0, key = { uris[it] }) { page ->
                ReelPage(uris[page], byUri[uris[page]], page == pager.settledPage, st, vm, prefs, close)
            }
            if (st.showSubs && !PipHub.inPip) SubtitleSheet(
                st, prefs, vm, hasPlayer = true,
                onLoadFile = { AppLock.bypass(); picker.launch(arrayOf("*/*")) },
                onRemove = {
                    scope.launch {
                        Subs.remove(ctx, uris[cur])
                        val auto = Subs.find(ctx, uris[cur], byUri[uris[cur]]?.name)
                        st.subLabel = auto?.label
                        Subs.applyToCurrent(player, cur, auto, onlyIfMissing = false)
                    }
                },
                onSelect = { Subs.select(player, it); vm.setPref { p -> p[K.subOn] = true } },
                onClose = { st.showSubs = false },
            )
        }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun ReelPage(
    uri: String, e: VideoEntity?, isCur: Boolean, st: PlayerState, vm: MainVm, prefs: Prefs, onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    var heart by remember { mutableStateOf(false) }
    var speedMenu by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    var editCaption by remember { mutableStateOf(false) }
    var seeking by remember { mutableStateOf(false) }
    var seekV by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(heart) { if (heart) { delay(650); heart = false } }

    // Back goes one step at a time: close whatever overlay is open before leaving the player.
    val overlayOpen = moreMenu || speedMenu || info || editCaption
    BackHandler(enabled = overlayOpen) {
        moreMenu = false; speedMenu = false; info = false; editCaption = false
    }

    Box(
        Modifier.fillMaxSize().pointerInput(isCur, uri) {
            detectTapGestures(
                onTap = { if (isCur) st.toggle() },
                onDoubleTap = { vm.like(uri); heart = true },
            )
        }
    ) {
        Thumb(uri, Modifier.fillMaxSize(), if (!PipHub.inPip && st.fill && (!isCur || st.portrait)) ContentScale.Crop else ContentScale.Fit)
        if (isCur) AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { c ->
                PlayerView(c).apply {
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setShutterBackgroundColor(AColor.TRANSPARENT)
                    setKeepContentOnPlayerReset(true)
                    subtitleView?.visibility = View.GONE     // subtitles are drawn by SubtitleOverlay (any script, full styling)
                }
            },
            update = {
                it.player = st.player
                it.resizeMode = if (!PipHub.inPip && st.fill && st.portrait) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
            },
            onRelease = { it.player = null },
        )

        if (!PipHub.inPip) {
        // scrims
        Box(Modifier.fillMaxWidth().height(170.dp).align(Alignment.TopCenter)
            .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent))))
        Box(Modifier.fillMaxWidth().height(340.dp).align(Alignment.BottomCenter)
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.82f)))))

        if (isCur && st.paused && st.error == null) Box(
            Modifier.align(Alignment.Center).size(76.dp).glass(CircleShape, strong = true), contentAlignment = Alignment.Center
        ) { Icon(Icons.Rounded.PlayArrow, "Play", tint = Color.White, modifier = Modifier.size(42.dp)) }

        if (isCur) st.error?.let { msg ->
            Column(Modifier.align(Alignment.Center).padding(32.dp).glass(RoundedCornerShape(24.dp), true).padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.ErrorOutline, null, tint = Color.White, modifier = Modifier.size(36.dp))
                Text(msg, color = Color.White, fontSize = 14.sp)
                Text("Swipe up for the next video.", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
            }
        }

        AnimatedVisibility(
            heart, Modifier.align(Alignment.Center),
            enter = scaleIn(spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessLow)) + fadeIn(),
            exit = fadeOut() + scaleOut(),
        ) { Icon(Icons.Rounded.Favorite, null, tint = Color.White, modifier = Modifier.size(120.dp)) }

        if (isCur) SubtitleOverlay(st, prefs)     // above the scrims so the text is never dimmed
        if (isCur) {
            BrightnessZone(st, Modifier.align(Alignment.CenterStart).padding(top = 40.dp))
            BrightnessIndicator(st, Modifier.align(Alignment.CenterStart))
        }
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 14.dp, vertical = 10.dp)) {
            // Top bar
            Row(Modifier.align(Alignment.TopCenter).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassIconButton(Icons.Rounded.ArrowBack, "Back", onBack, size = 42.dp, tint = Color.White)
                Text("ReelVault", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Box {
                    GlassChip("${st.speed}x".replace(".0x", "x"), { speedMenu = true }, icon = Icons.Rounded.Speed)
                    GlassMenu(speedMenu, { speedMenu = false }) {
                        listOf(0.5f, 1f, 1.5f, 2f).forEach { s ->
                            DropdownMenuItem(
                                text = { Text("${s}x".replace(".0x", "x")) },
                                onClick = { st.speed = s; st.player.setPlaybackSpeed(s); speedMenu = false },
                            )
                        }
                    }
                }
                GlassIconButton(if (prefs.subOn) Icons.Rounded.ClosedCaption else Icons.Rounded.ClosedCaptionDisabled, "Subtitles",
                    { st.showSubs = true }, size = 42.dp, tint = Color.White)
                if (PipHub.supported(ctx)) GlassIconButton(Icons.Rounded.PictureInPictureAlt, "Picture in picture",
                    { st.onPip() }, size = 42.dp, tint = Color.White)
                // Tap: volume slider. Long press: mute / unmute.
                GlassIconButton(if (st.volume == 0f) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp, "Volume",
                    { st.showVol = !st.showVol }, size = 42.dp, tint = Color.White,
                    onLongClick = { st.toggleMute() })
            }
            if (isCur) AnimatedVisibility(st.showVol, Modifier.align(Alignment.TopEnd).padding(top = 54.dp), enter = fadeIn(), exit = fadeOut()) {
                Row(Modifier.width(230.dp).glass(RoundedCornerShape(24.dp), true).padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.bounceClick { st.toggleMute() }) {
                        Icon(if (st.volume == 0f) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp, "Mute",
                            tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                    Slider(st.volume, { st.volume = it; st.player.volume = it; if (it > 0f) st.lastVolume = it }, Modifier.weight(1f),
                        colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White, inactiveTrackColor = Color.White.copy(alpha = 0.3f)))
                }
            }

            // Bottom block: info + action rail side by side, glass controls underneath (nothing overlaps)
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                    Column(Modifier.weight(1f).padding(end = 10.dp, bottom = 2.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Avatar(prefs.avatar, prefs.name, 38.dp)
                            Text(prefs.handle.ifBlank { prefs.name.ifBlank { "reelvault" } }, color = Color.White,
                                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text(e?.name ?: "", color = Color.White, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!e?.caption.isNullOrBlank()) Text(e!!.caption, color = Color.White.copy(alpha = 0.9f), maxLines = 2,
                            overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                    }
                    // Right action rail
                    Column(horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        RailButton(if (e?.liked == true) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, "Like",
                            Color.White) { vm.toggleLike(uri) }
                        RailButton(if (e?.favorite == true) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder, "Save",
                            Color.White) { vm.toggleFavorite(uri) }
                        RailButton(Icons.Rounded.Share, "Share", Color.White) {
                            val i = Intent(Intent.ACTION_SEND).apply {
                                type = "video/*"; putExtra(Intent.EXTRA_STREAM, uri.toUri())
                                clipData = ClipData.newRawUri("", uri.toUri()); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            AppLock.bypass(); ctx.startActivity(Intent.createChooser(i, "Share video"))
                        }
                        Box {
                            RailButton(Icons.Rounded.MoreVert, "More", Color.White) { moreMenu = true }
                            GlassMenu(moreMenu, { moreMenu = false }) {
                                DropdownMenuItem({ Text("Edit caption") }, { moreMenu = false; editCaption = true }, leadingIcon = { Icon(Icons.Rounded.Edit, null) })
                                DropdownMenuItem({ Text("Video info") }, { moreMenu = false; info = true }, leadingIcon = { Icon(Icons.Rounded.Info, null) })
                                DropdownMenuItem({ Text("Open with…") }, {
                                    moreMenu = false
                                    val i = Intent(Intent.ACTION_VIEW).apply { setDataAndType(uri.toUri(), "video/*"); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                                    AppLock.bypass(); runCatching { ctx.startActivity(Intent.createChooser(i, "Open with")) }
                                }, leadingIcon = { Icon(Icons.Rounded.OpenInNew, null) })
                                DropdownMenuItem({ Text(if (st.fill) "Fill screen: on" else "Fill screen: off") }, {
                                    st.fill = !st.fill; moreMenu = false
                                }, leadingIcon = { Icon(Icons.Rounded.Fullscreen, null) })
                                DropdownMenuItem({ Text(if (st.loop) "Loop: on" else "Loop: off") }, {
                                    st.loop = !st.loop
                                    st.player.repeatMode = if (st.loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                                    moreMenu = false
                                }, leadingIcon = { Icon(Icons.Rounded.Repeat, null) })
                                DropdownMenuItem({ Text("Subtitles…") }, { moreMenu = false; st.showSubs = true },
                                    leadingIcon = { Icon(Icons.Rounded.Subtitles, null) })
                                DropdownMenuItem({ Text(if (prefs.bgAudio) "Background audio: on" else "Background audio: off") }, {
                                    vm.setPref { it[K.bgAudio] = !prefs.bgAudio }; moreMenu = false
                                }, leadingIcon = { Icon(Icons.Rounded.Headphones, null) })
                                DropdownMenuItem({ Text(if (prefs.autoPip) "Auto PiP: on" else "Auto PiP: off") }, {
                                    vm.setPref { it[K.autoPip] = !prefs.autoPip }; moreMenu = false
                                }, leadingIcon = { Icon(Icons.Rounded.PictureInPictureAlt, null) })
                                DropdownMenuItem({ Text("Hide reel") }, {
                                    moreMenu = false; vm.hide(listOf(uri)); onBack()
                                }, leadingIcon = { Icon(Icons.Rounded.VisibilityOff, null) })
                            }
                        }
                    }

                }
                Row(
                    Modifier.fillMaxWidth().glass(RoundedCornerShape(28.dp), true).padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.bounceClick { if (isCur) st.toggle() }.size(40.dp), contentAlignment = Alignment.Center) {
                        Icon(if (st.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, "Play/pause", tint = Color.White)
                    }
                    val frac = if (isCur && st.dur > 0) (st.pos.toFloat() / st.dur).coerceIn(0f, 1f) else 0f
                    WaveSeekBar(
                        value = if (seeking) seekV else frac,
                        animate = isCur && st.playing && !st.paused,
                        onChange = { seeking = true; seekV = it },
                        onDone = { if (isCur) st.player.seekTo((seekV * st.dur).toLong()); seeking = false },
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    )
                    Text("${fmtDur(if (isCur) st.pos else 0)} / ${fmtDur(if (isCur) st.dur else e?.durationMs ?: 0)}",
                        color = Color.White, fontSize = 11.sp, maxLines = 1)
                    Box(Modifier.bounceClick { st.full = !st.full }.size(40.dp), contentAlignment = Alignment.Center) {
                        Icon(if (st.full) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen, "Full screen", tint = Color.White)
                    }
                }
            }
        }
        } // !PipHub.inPip
    }

    if (info && e != null) AlertDialog(
        onDismissRequest = { info = false }, confirmButton = { TextButton({ info = false }) { Text("Close") } },
        title = { Text("Video info") },
        text = {
            Text("Name: ${e.name}\nFolder: ${e.folder}\nDuration: ${fmtDur(e.durationMs)}\nSize: ${fmtSize(e.size)}\nAdded: ${fmtDate(e.dateAdded)}")
        },
    )
    if (editCaption && e != null) {
        var text by remember { mutableStateOf(e.caption) }
        AlertDialog(
            onDismissRequest = { editCaption = false },
            title = { Text("Caption") },
            text = { OutlinedTextField(text, { text = it.take(200) }, maxLines = 4, placeholder = { Text("Good vibes only #reels") }) },
            confirmButton = { TextButton({ vm.setCaption(uri, text); editCaption = false }) { Text("Save") } },
            dismissButton = { TextButton({ editCaption = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun RailButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, tint: Color, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        GlassIconButton(icon, label, onClick, size = 50.dp, tint = tint)
        Text(label, color = Color.White, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
    }
}

/** Modern wavy progress: the played part ripples like a wave while playing, the rest is a calm line. */
@Composable
private fun WaveSeekBar(value: Float, animate: Boolean, onChange: (Float) -> Unit, onDone: () -> Unit, modifier: Modifier = Modifier) {
    var w by remember { mutableFloatStateOf(1f) }
    var dragging by remember { mutableStateOf(false) }
    var phase by remember { mutableFloatStateOf(0f) }
    val amp by animateFloatAsState(if (animate && !dragging) 1f else 0f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessLow), label = "amp")
    LaunchedEffect(animate) {
        if (animate) while (true) withFrameNanos { phase = (it / 1_000_000_000f) * 7f }
    }
    Canvas(
        modifier.height(32.dp).onSizeChanged { w = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(Unit) { detectTapGestures { o -> onChange((o.x / w).coerceIn(0f, 1f)); onDone() } }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { dragging = true; onChange((it.x / w).coerceIn(0f, 1f)) },
                    onDragEnd = { dragging = false; onDone() },
                    onDragCancel = { dragging = false; onDone() },
                ) { change, _ -> onChange((change.position.x / w).coerceIn(0f, 1f)) }
            }
    ) {
        val cy = size.height / 2
        val x = value.coerceIn(0f, 1f) * size.width
        val stroke = 3.5.dp.toPx()
        // remaining (calm) line
        drawLine(Color.White.copy(alpha = 0.30f), Offset(x, cy), Offset(size.width, cy), stroke * 0.8f, StrokeCap.Round)
        // played wave
        val path = Path()
        val a = 3.5.dp.toPx() * amp
        val wl = 26.dp.toPx()
        var px = 0f
        path.moveTo(0f, cy)
        while (px <= x) {
            val fade = (px / 24.dp.toPx()).coerceIn(0f, 1f)          // start flat, ripple grows in
            path.lineTo(px, cy + a * fade * kotlin.math.sin(px / wl * 6.2831855f - phase))
            px += 3f
        }
        path.lineTo(x, cy)
        drawPath(path, Brush.horizontalGradient(listOf(Color.White, Color(0xFFBDBDBD)), 0f, size.width.coerceAtLeast(1f)),
            style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        // pill thumb
        drawRoundRect(Color.White, Offset(x - 2.5.dp.toPx(), cy - (if (dragging) 13.dp else 10.dp).toPx()),
            Size(5.dp.toPx(), (if (dragging) 26.dp else 20.dp).toPx()), CornerRadius(3.dp.toPx()))
    }
}
