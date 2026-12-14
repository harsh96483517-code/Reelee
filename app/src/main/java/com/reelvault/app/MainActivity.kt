package com.reelvault.app

import android.Manifest
import android.os.*
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.glass.GlasmioBackdropHost
import io.github.neoruaa.glasmio.icons.SfSymbol
import io.github.neoruaa.glasmio.ui.*

class MainActivity : FragmentActivity() {
    private val vm: MainVm by viewModels()
    private var stoppedAt = 0L
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            GlasmioTheme {
                val d = LocalDensity.current
                // Everything 10% smaller.
                CompositionLocalProvider(LocalDensity provides Density(d.density * 0.9f, d.fontScale)) {
                    if (AppLock.locked) UnlockPanel("ReelVault", "Draw your pattern", { AppLock.locked = false }) else App(vm)
                }
            }
        }
    }
    override fun onStop() { super.onStop(); stoppedAt = SystemClock.elapsedRealtime() }
    override fun onStart() {
        super.onStart()
        if (AppLock.isSet && stoppedAt > 0 && !AppLock.consumeBypass() && SystemClock.elapsedRealtime() - stoppedAt >= AppLock.timeoutMs) AppLock.locked = true
    }
}

@Composable
private fun App(vm: MainVm) {
    var tab by remember { mutableIntStateOf(0) }
    var lib by remember { mutableIntStateOf(0) }
    var search by remember { mutableStateOf(false) }
    var req by remember { mutableStateOf<PlayRequest?>(null) }
    var flow by remember { mutableStateOf("") }
    val selected = remember { mutableStateListOf<String>() }
    val all by vm.all.collectAsState()
    val visible by vm.visible.collectAsState()
    val query by vm.query.collectAsState()
    val folder by vm.folderFilter.collectAsState()
    val folders by vm.folders.collectAsState()
    val prefs by vm.prefs.collectAsState()
    val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) vm.refresh() }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { if (it != null) vm.addFolder(it) }
    LaunchedEffect(Unit) { ask.launch(perm) }

    req?.let { ReelsScreen(vm, it) { req = null }; return }
    when (flow) {
        "set" -> { PatternSetup({ flow = "" }, { flow = "" }); return }
        "auth" -> { UnlockPanel("Hidden vault", "Verify it's you", { flow = "vault" }, { flow = "" }); return }
        "vault" -> { VaultScreen(vm, { flow = "" }, { req = it }); return }
        "remove" -> { UnlockPanel("Remove lock", "Confirm pattern", { AppLock.clear(); flow = "" }, { flow = "" }); return }
    }
    BackHandler(tab != 0 || search || selected.isNotEmpty()) { selected.clear(); search = false; vm.query.value = ""; tab = 0 }

    val list = when {
        tab == 1 && lib == 1 -> all.filter { it.favorite }
        tab == 1 && lib == 2 -> all.filter { it.liked }
        else -> visible
    }
    val tabs = listOf(
        GlasmioTabItem(0, "Home", SfSymbol.House),
        GlasmioTabItem(1, "Library", SfSymbol.SquareStack),
        GlasmioTabItem(2, "Settings", SfSymbol.Gearshape),
    )
    val compact = remember { mutableStateOf(0f) }
    val grid = rememberLazyGridState()

    GlasmioBackdropHost(
        modifier = Modifier.fillMaxSize(),
        sampledContent = {
            AppBackground()
            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                Text(tabs[tab].label, style = GlasmioTheme.typography.headlineLarge, modifier = Modifier.padding(16.dp, 8.dp))
                if (search && tab != 2) BasicTextField(query, { vm.query.value = it }, singleLine = true,
                    textStyle = LocalTextStyle.current.copy(color = LocalContentColor.current), cursorBrush = SolidColor(LocalContentColor.current),
                    modifier = Modifier.fillMaxWidth().padding(12.dp, 4.dp).glass(GlasmioTheme.shapes.small).padding(14.dp),
                    decorationBox = { field -> Box { if (query.isEmpty()) Text("Search videos"); field() } })
                if (selected.isNotEmpty()) Chips {
                    GlassChip("Hide ${selected.size}", { vm.hide(selected.toList()); selected.clear() })
                    GlassChip("Save", { vm.favoriteMany(selected.toList(), true); selected.clear() })
                    GlassChip("Cancel", { selected.clear() })
                }
                if (tab == 1) Chips {
                    listOf("Albums", "Saved", "Liked").forEachIndexed { i, n -> GlassChip(n, { lib = i; vm.folderFilter.value = null }, selected = lib == i) }
                    GlassChip("Hidden", { flow = if (AppLock.isSet) "auth" else "set" }, icon = Icons.Rounded.Lock)
                }
                if (tab == 1 && lib == 0) Chips {
                    folders.forEach { (name, count) -> GlassChip("$name ($count)", { vm.folderFilter.value = if (folder == name) null else name }, selected = folder == name) }
                }
                if (tab == 2) Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 120.dp)) {
                    Toggle("Auto-scan", prefs.auto) { v -> vm.setPref { it[K.auto] = v } }
                    Toggle("Remember position", prefs.remember) { v -> vm.setPref { it[K.remember] = v } }
                    Toggle("Loop video", prefs.loop) { v -> vm.setPref { it[K.loop] = v } }
                    if (AppLock.isSet) {
                        var fp by remember { mutableStateOf(AppLock.fingerprint) }
                        Toggle("Fingerprint unlock", fp) { fp = it; AppLock.fingerprint = it }
                        GlasmioListRow(title = "Remove app lock", onClick = { flow = "remove" })
                    } else GlasmioListRow(title = "Set app lock", onClick = { flow = "set" })
                    GlasmioListRow(title = "Add folder", onClick = { AppLock.bypass(); pickFolder.launch(null) })
                    GlasmioListRow(title = "Rescan library", onClick = { ask.launch(perm) })
                } else if (list.isEmpty()) EmptyState(Icons.Rounded.VideoLibrary, "No videos", "Nothing here yet")
                else VideoGrid(list, grid, 120.dp, selected, { if (it in selected) selected.remove(it) else selected.add(it) }) { i ->
                    if (selected.isNotEmpty()) { val u = list[i].uri; if (u in selected) selected.remove(u) else selected.add(u) }
                    else req = PlayRequest(list.map { it.uri }, i)
                }
            }
        },
        overlayContent = {
            Row(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlasmioNavigationBar(items = tabs, selectedKey = tab, onSelected = { tab = it; selected.clear(); vm.folderFilter.value = null }, onExpand = {},
                    compactProgress = compact, compactSize = 48.dp, modifier = Modifier.weight(1f))
                GlassIconButton(Icons.Rounded.PlayArrow, "Play reels", { if (all.isNotEmpty()) req = PlayRequest(all.map { it.uri }.shuffled(), 0) }, size = 48.dp)
                GlassIconButton(Icons.Rounded.Search, "Search", { if (tab == 2) tab = 0; search = !search; if (!search) vm.query.value = "" }, size = 48.dp)
            }
        },
    )
}

@Composable
private fun Chips(content: @Composable RowScope.() -> Unit) =
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(12.dp, 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)

@Composable
private fun Toggle(title: String, value: Boolean, set: (Boolean) -> Unit) =
    GlasmioListRow(title = title, trailing = { GlasmioSwitch(value, set) })
