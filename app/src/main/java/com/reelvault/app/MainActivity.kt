package com.reelvault.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import io.github.neoruaa.glasmio.core.*
import io.github.neoruaa.glasmio.glass.*
import io.github.neoruaa.glasmio.icons.SfSymbol
import io.github.neoruaa.glasmio.ui.*

class MainActivity : ComponentActivity() {
    private val vm: MainVm by viewModels()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { GlasmioTheme { App(vm) } }
    }
}

@Composable
private fun App(vm: MainVm) {
    var tab by remember { mutableIntStateOf(0) }
    var req by remember { mutableStateOf<PlayRequest?>(null) }
    val videos by vm.visible.collectAsState()
    val favorites by vm.favorites.collectAsState()
    val prefs by vm.prefs.collectAsState()
    val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) vm.refresh() }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { if (it != null) vm.addFolder(it) }
    LaunchedEffect(Unit) { ask.launch(perm) }

    req?.let { Player(vm, it) { req = null }; return }
    BackHandler(tab != 0) { tab = 0 }
    val compact = remember { mutableStateOf(0f) }
    val tabs = listOf(
        GlasmioTabItem(0, "Home", SfSymbol.House),
        GlasmioTabItem(1, "Favorites", SfSymbol.Heart),
        GlasmioTabItem(2, "Settings", SfSymbol.Gearshape),
    )
    GlasmioBackdropHost(
        modifier = Modifier.fillMaxSize(),
        sampledContent = {
            GlasmioBackdropHost(
                modifier = Modifier.fillMaxSize(),
                sampledContent = { Box(Modifier.fillMaxSize().background(GlasmioTheme.colors.groupedBackground)) },
                overlayContent = {
                    val list = if (tab == 1) favorites else videos
                    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(16.dp, 16.dp, 16.dp, 120.dp)) {
                        item { Text(tabs[tab].label, style = GlasmioTheme.typography.headlineLarge, modifier = Modifier.padding(bottom = 16.dp)) }
                        if (tab < 2) {
                            if (list.isEmpty()) item { Text("No videos yet") }
                            else item { GlasmioButton({ req = PlayRequest(list.map { it.uri }.shuffled(), 0) }) { Text("Play reels") } }
                            items(list, key = { it.uri }) { v ->
                                GlasmioListRow(
                                    title = v.name,
                                    subtitle = "${fmtDur(v.durationMs)} • ${fmtSize(v.size)}",
                                    leading = { AsyncImage(v.uri, null, Modifier.size(56.dp).clip(GlasmioTheme.shapes.small), contentScale = ContentScale.Crop) },
                                    onClick = { req = PlayRequest(list.map { it.uri }, list.indexOf(v)) },
                                )
                            }
                        } else item {
                            Column {
                                Toggle("Auto-scan", prefs.auto) { v -> vm.setPref { it[K.auto] = v } }
                                Toggle("Remember position", prefs.remember) { v -> vm.setPref { it[K.remember] = v } }
                                Toggle("Loop video", prefs.loop) { v -> vm.setPref { it[K.loop] = v } }
                                GlasmioListRow(title = "Add folder", onClick = { folder.launch(null) })
                                GlasmioListRow(title = "Rescan library", onClick = { ask.launch(perm) })
                            }
                        }
                    }
                },
            )
        },
        overlayContent = {
            GlasmioNavigationBar(
                items = tabs, selectedKey = tab, onSelected = { tab = it }, onExpand = {},
                compactProgress = compact, compactSize = 56.dp,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp),
            )
        },
    )
}

@Composable
private fun Toggle(title: String, value: Boolean, set: (Boolean) -> Unit) =
    GlasmioListRow(title = title, trailing = { GlasmioSwitch(value, set) })
