package com.reelvault.app

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Locale

/** A subtitle file that has been converted to UTF-8 and stored in the app's private storage. */
data class SubFile(val file: File, val mime: String, val label: String)

/** One selectable text track (embedded in the video, or the external file we attached). */
data class TrackOpt(val label: String, val selected: Boolean, val group: Tracks.Group)

/**
 * External subtitles: SRT, ASS / SSA (and VTT). Files are read once, decoded (UTF-8 / UTF-16 / BOM, falling
 * back to Windows-1252) and re-saved as UTF-8, so every language shows correctly and no storage permission
 * is needed afterwards. They are handed to ExoPlayer as MediaItem.SubtitleConfiguration (sideloaded text track).
 */
object Subs {
    private val exts = listOf("srt", "ass", "ssa", "vtt")
    private const val MAX_BYTES = 8 * 1024 * 1024

    private fun dir(ctx: Context) = File(ctx.filesDir, "subs").apply { mkdirs() }
    private fun sp(ctx: Context) = ctx.getSharedPreferences("rv_subs", Context.MODE_PRIVATE)
    private fun key(videoUri: String): String =
        MessageDigest.getInstance("SHA-1").digest(videoUri.toByteArray()).joinToString("") { "%02x".format(it) }.take(20)

    fun mimeFor(name: String): String? = when (name.substringAfterLast('.', "").lowercase()) {
        "srt" -> MimeTypes.APPLICATION_SUBRIP
        "ass", "ssa" -> MimeTypes.TEXT_SSA
        "vtt" -> MimeTypes.TEXT_VTT
        else -> null
    }

    fun displayName(ctx: Context, uri: Uri): String? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment

    // ---- stored (manually chosen) subtitle of a video
    fun saved(ctx: Context, videoUri: String): SubFile? {
        val v = sp(ctx).getString("v:${key(videoUri)}", null) ?: return null
        val ext = v.substringBefore('|')
        val f = File(dir(ctx), "m_${key(videoUri)}.$ext")
        if (!f.isFile) return null
        return SubFile(f, mimeFor("x.$ext") ?: return null, v.substringAfter('|'))
    }

    fun remove(ctx: Context, videoUri: String) {
        val v = sp(ctx).getString("v:${key(videoUri)}", null)
        if (v != null) File(dir(ctx), "m_${key(videoUri)}.${v.substringBefore('|')}").delete()
        sp(ctx).edit().remove("v:${key(videoUri)}").apply()
    }

    /** Manual load: user picked a file from storage. Remembered for this video. */
    suspend fun import(ctx: Context, videoUri: String, src: Uri, name: String): SubFile = withContext(Dispatchers.IO) {
        val ext = name.substringAfterLast('.', "").lowercase()
        val mime = mimeFor(name) ?: throw IllegalArgumentException("Pick an .srt, .ass, .ssa or .vtt file.")
        remove(ctx, videoUri)                       // drop an older file (maybe another extension)
        val f = convert(ctx, src, File(dir(ctx), "m_${key(videoUri)}.$ext"))
        sp(ctx).edit().putString("v:${key(videoUri)}", "$ext|$name").apply()
        SubFile(f, mime, name)
    }

    private fun convert(ctx: Context, src: Uri, out: File): File {
        val bytes = ctx.contentResolver.openInputStream(src)?.use { it.readBytes() }
            ?: throw IllegalStateException("Couldn't open the subtitle file.")
        if (bytes.isEmpty()) throw IllegalStateException("The subtitle file is empty.")
        if (bytes.size > MAX_BYTES) throw IllegalStateException("The subtitle file is too large.")
        out.writeText(decode(bytes), Charsets.UTF_8)
        return out
    }

    private fun decode(b: ByteArray): String {
        if (b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()) return String(b, 3, b.size - 3, Charsets.UTF_8)
        if (b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) return String(b, 2, b.size - 2, Charsets.UTF_16LE)
        if (b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) return String(b, 2, b.size - 2, Charsets.UTF_16BE)
        return try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString()
        } catch (_: CharacterCodingException) {
            String(b, Charset.forName("windows-1252"))
        }
    }

    // ---- automatic detection (same folder, same name)
    suspend fun find(ctx: Context, videoUri: String, videoName: String?): SubFile? =
        saved(ctx, videoUri) ?: detect(ctx, videoUri, videoName)

    private suspend fun detect(ctx: Context, videoUri: String, videoName: String?): SubFile? = withContext(Dispatchers.IO) {
        runCatching {
            val base = videoName?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: return@runCatching null
            val uri = Uri.parse(videoUri)
            val candidates = when {
                uri.authority == MediaStore.AUTHORITY -> siblingsMediaStore(ctx, uri, base)
                DocumentsContract.isTreeUri(uri) -> siblingsTree(ctx, uri)
                else -> emptyList()
            }
            val best = candidates
                .filter { (_, n) -> n.lowercase().startsWith(base.lowercase()) && n.substringAfterLast('.', "").lowercase() in exts }
                .sortedWith(compareBy({ !it.second.substringBeforeLast('.').equals(base, true) }, { exts.indexOf(it.second.substringAfterLast('.').lowercase()) }, { it.second.length }))
                .firstOrNull() ?: return@runCatching null
            val ext = best.second.substringAfterLast('.').lowercase()
            val out = convert(ctx, best.first, File(dir(ctx), "a_${key(videoUri)}.$ext"))
            SubFile(out, mimeFor(best.second) ?: return@runCatching null, best.second)
        }.getOrNull()
    }

    /** Videos opened through a folder the user granted (Storage Access Framework). */
    private fun siblingsTree(ctx: Context, video: Uri): List<Pair<Uri, String>> {
        val docId = DocumentsContract.getDocumentId(video)
        val parent = if ('/' in docId) docId.substringBeforeLast('/') else docId.substringBefore(':') + ":"
        val tree = DocumentsContract.buildTreeDocumentUri(video.authority, DocumentsContract.getTreeDocumentId(video))
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
        val out = ArrayList<Pair<Uri, String>>()
        ctx.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            while (it.moveToNext()) out += DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0)) to (it.getString(1) ?: "")
        }
        return out
    }

    /** MediaStore videos: works where Android lets the app see the neighbouring file; otherwise the user loads it manually. */
    private fun siblingsMediaStore(ctx: Context, video: Uri, base: String): List<Pair<Uri, String>> {
        val out = ArrayList<Pair<Uri, String>>()
        if (Build.VERSION.SDK_INT >= 29) {
            var rel: String? = null; var vol: String? = null
            ctx.contentResolver.query(video, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.VOLUME_NAME), null, null, null)?.use {
                if (it.moveToFirst()) { rel = it.getString(0); vol = it.getString(1) }
            }
            val r = rel ?: return out
            val files = MediaStore.Files.getContentUri(vol ?: MediaStore.VOLUME_EXTERNAL)
            ctx.contentResolver.query(
                files, arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DISPLAY_NAME),
                "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
                arrayOf(r, base.replace("%", "").replace("_", "") + "%"), null,
            )?.use { while (it.moveToNext()) out += ContentUris.withAppendedId(files, it.getLong(0)) to (it.getString(1) ?: "") }
        } else {
            @Suppress("DEPRECATION")
            ctx.contentResolver.query(video, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use {
                if (it.moveToFirst()) File(it.getString(0)).parentFile?.listFiles()?.forEach { f -> out += Uri.fromFile(f) to f.name }
            }
        }
        return out
    }

    // ---- hooking subtitles into ExoPlayer
    fun MediaItem.withSub(sf: SubFile?): MediaItem = buildUpon().setSubtitleConfigurations(
        if (sf == null) emptyList() else listOf(
            MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(sf.file)).setMimeType(sf.mime)
                .setLabel(sf.label).setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build(),
        ),
    ).build()

    private fun MediaItem.hasSub() = localConfiguration?.subtitleConfigurations?.isNotEmpty() == true

    /** Before swiping to [index]: attach its subtitle while it is NOT the playing item (no hiccup). */
    fun attachUpcoming(p: Player, index: Int, sf: SubFile?) {
        if (sf == null || index !in 0 until p.mediaItemCount) return
        val item = p.getMediaItemAt(index)
        if (!item.hasSub()) p.replaceMediaItem(index, item.withSub(sf))
    }

    /** The playing item changes its subtitle (manual load, or auto-detect after a notification skip). Keeps the position. */
    fun applyToCurrent(p: Player, index: Int, sf: SubFile?, onlyIfMissing: Boolean) {
        if (index !in 0 until p.mediaItemCount) return
        val item = p.getMediaItemAt(index)
        if (onlyIfMissing && (sf == null || item.hasSub())) return
        val pos = p.currentPosition
        val play = p.playWhenReady
        p.replaceMediaItem(index, item.withSub(sf))
        p.seekTo(index, pos)
        p.playWhenReady = play
    }

    // ---- tracks
    fun textTracks(t: Tracks): List<TrackOpt> = t.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.isSupported }
        .mapIndexed { i, g ->
            val f = g.getTrackFormat(0)
            val lang = f.language?.takeIf { it != "und" }?.let { Locale.forLanguageTag(it).displayLanguage.ifBlank { it } }
            val label = f.label ?: lang ?: "Track ${i + 1}"
            TrackOpt(label, g.isSelected, g)
        }

    fun setEnabled(p: Player, on: Boolean) {
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !on).build()
    }

    fun select(p: Player, opt: TrackOpt) {
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setOverrideForType(TrackSelectionOverride(opt.group.mediaTrackGroup, 0)).build()
    }
}

// ============================ UI ============================

val SubColors = listOf(0xFFFFFFFF, 0xFFFFEB3B, 0xFF80DEEA, 0xFFA5D6A7, 0xFFFFB74D, 0xFFCFCFCF).map { it.toInt() }

/** Subtitles drawn by us (Compose text): full control of size, colour, background and position, any script. */
@Composable
internal fun SubtitleOverlay(st: PlayerState, prefs: Prefs) {
    if (!prefs.subOn || st.cue.isBlank()) return
    val align = when (prefs.subPos) { 0 -> Alignment.TopCenter; 1 -> Alignment.Center; else -> Alignment.BottomCenter }
    Box(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 24.dp),
        contentAlignment = align,
    ) {
        Text(
            st.cue,
            color = Color(prefs.subColor), fontSize = prefs.subSize.sp, lineHeight = (prefs.subSize * 1.3f).sp,
            textAlign = TextAlign.Center, fontWeight = FontWeight.Medium,
            style = TextStyle(shadow = Shadow(Color.Black, blurRadius = 8f)),
            modifier = Modifier
                .padding(top = if (prefs.subPos == 0) 96.dp else 0.dp, bottom = if (prefs.subPos == 2) 190.dp else 0.dp)
                .clip(RoundedCornerShape(10.dp)).background(Color.Black.copy(alpha = prefs.subBg))
                .padding(horizontal = 12.dp, vertical = 5.dp),
        )
    }
}

@Composable
internal fun SubtitleSheet(
    st: PlayerState, prefs: Prefs, vm: MainVm, hasPlayer: Boolean,
    onLoadFile: () -> Unit, onRemove: () -> Unit, onSelect: (TrackOpt) -> Unit, onClose: () -> Unit,
) {
    val shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    val noRipple = remember { MutableInteractionSource() }
    var size by remember(prefs.subSize) { mutableFloatStateOf(prefs.subSize) }
    var bg by remember(prefs.subBg) { mutableFloatStateOf(prefs.subBg) }
    val maxH = (LocalConfiguration.current.screenHeightDp * 0.86f).dp
    val sliderColors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White, inactiveTrackColor = Color.White.copy(alpha = 0.3f))

    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)).clickable(noRipple, null) { onClose() }) {
        Column(
            Modifier.align(Alignment.BottomCenter).widthIn(max = 560.dp).fillMaxWidth().heightIn(max = maxH)
                .clip(shape).background(Color(0xF2101014)).glass(shape, strong = true)
                .clickable(remember { MutableInteractionSource() }, null) {}
                .navigationBarsPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Subtitles", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Switch(
                    prefs.subOn, { v -> vm.setPref { it[K.subOn] = v } },
                    colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = Color.White,
                        uncheckedThumbColor = Color.White, uncheckedTrackColor = Color.White.copy(alpha = 0.25f)),
                )
                Spacer(Modifier.width(8.dp))
                GlassIconButton(Icons.Rounded.Close, "Close", onClose, size = 38.dp, tint = Color.White)
            }

            Text(
                st.subMsg ?: st.subLabel?.let { "Loaded: $it" } ?: if (st.tracks.isEmpty()) "No subtitle found for this video." else "Subtitle tracks found.",
                color = Color.White.copy(alpha = 0.75f), fontSize = 13.sp,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassChip("Load file (SRT / ASS)", onLoadFile, icon = Icons.Rounded.FolderOpen)
                if (st.subLabel != null) GlassChip("Remove", onRemove, icon = Icons.Rounded.Delete)
            }
            if (st.tracks.isNotEmpty() && hasPlayer) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(st.tracks) { t -> GlassChip(t.label, { onSelect(t) }, selected = t.selected && prefs.subOn) }
                }
            }

            Text("Text size  ${size.toInt()}", color = Color.White, fontSize = 14.sp)
            Slider(size, { size = it }, valueRange = 12f..40f, onValueChangeFinished = { vm.setPref { it[K.subSize] = size } }, colors = sliderColors)

            Text("Colour", color = Color.White, fontSize = 14.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                SubColors.forEach { c ->
                    Box(
                        Modifier.size(34.dp).clip(CircleShape).background(Color(c))
                            .clickable { vm.setPref { it[K.subColor] = c } },
                        contentAlignment = Alignment.Center,
                    ) { if (prefs.subColor == c) Icon(Icons.Rounded.Check, "Selected", tint = Color.Black, modifier = Modifier.size(18.dp)) }
                }
            }

            Text("Background  ${(bg * 100).toInt()}%", color = Color.White, fontSize = 14.sp)
            Slider(bg, { bg = it }, valueRange = 0f..1f, onValueChangeFinished = { vm.setPref { it[K.subBg] = bg } }, colors = sliderColors)

            Text("Position", color = Color.White, fontSize = 14.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Top", "Center", "Bottom").forEachIndexed { i, l ->
                    GlassChip(l, { vm.setPref { it[K.subPos] = i } }, selected = prefs.subPos == i)
                }
            }

            Text(
                "Subtitle preview · उपशीर्षक · العربية · 字幕", color = Color(prefs.subColor), fontSize = size.sp, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = maxOf(bg, 0.25f))).padding(12.dp),
            )
        }
    }
}
