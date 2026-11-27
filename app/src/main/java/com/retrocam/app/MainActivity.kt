package com.retrocam.app

import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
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
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.retrocam.app.export.MediaExporter
import com.retrocam.app.gl.RetroPreviewSurfaceView
import com.retrocam.app.model.AspectMode
import com.retrocam.app.model.CameraEra
import com.retrocam.app.model.InstagramFilter
import com.retrocam.app.model.RetroSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

data class MediaQueueItem(
    val uri: Uri,
    val isVideo: Boolean,
    val width: Int,
    val height: Int,
    val durationMs: Long,
)

class MainActivity : ComponentActivity() {

    private var incomingUrisState = mutableStateOf<List<Uri>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        extractIncomingUris(intent)?.let { incomingUrisState.value = it }

        setContent {
            val lightScheme = lightColorScheme(
                primary = Color(0xFF2563EB),
                onPrimary = Color.White,
                background = Color(0xFFF1F5F9),
                surface = Color.White,
                onBackground = Color(0xFF0F172A),
                onSurface = Color(0xFF0F172A),
                surfaceVariant = Color(0xFFE2E8F0),
                onSurfaceVariant = Color(0xFF475569),
            )
            MaterialTheme(colorScheme = lightScheme) {
                RetroCamScreen(
                    incomingUris = incomingUrisState.value,
                    onConsumeIncoming = { incomingUrisState.value = emptyList() },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractIncomingUris(intent)?.let { incomingUrisState.value = it }
    }

    private fun extractIncomingUris(intent: Intent?): List<Uri>? {
        if (intent == null) return null
        return when (intent.action) {
            Intent.ACTION_SEND -> {
                @Suppress("DEPRECATION")
                val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                uri?.let { listOf(it) }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                @Suppress("DEPRECATION")
                val list = intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                list?.takeIf { it.isNotEmpty() }
            }
            Intent.ACTION_VIEW -> intent.data?.let { listOf(it) }
            else -> null
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RetroCamScreen(
    incomingUris: List<Uri>,
    onConsumeIncoming: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var queue by remember { mutableStateOf<List<MediaQueueItem>>(emptyList()) }
    var currentIdx by remember { mutableIntStateOf(0) }
    var settings by remember { mutableStateOf(RetroSettings()) }
    var selectedTab by remember { mutableIntStateOf(0) }

    var isPlaying by remember { mutableStateOf(false) }
    var isMuted by remember { mutableStateOf(false) }
    var videoPositionMs by remember { mutableLongStateOf(0L) }
    var holdOriginal by remember { mutableStateOf(false) }

    var isExporting by remember { mutableStateOf(false) }
    var exportProgress by remember { mutableFloatStateOf(0f) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var lastExportedUri by remember { mutableStateOf<Uri?>(null) }
    val cancelFlag = remember { AtomicBoolean(false) }

    var previewViewRef by remember { mutableStateOf<RetroPreviewSurfaceView?>(null) }

    val exoPlayer = remember {
        ExoPlayer.Builder(context).build().apply {
            repeatMode = Player.REPEAT_MODE_ALL
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            exoPlayer.release()
            previewViewRef?.release()
        }
    }

    // Update OpenGL shader uniforms immediately (< 1ms)
    LaunchedEffect(settings, holdOriginal, previewViewRef) {
        previewViewRef?.settings = if (holdOriginal) settings.copy(splitPosition = 1f) else settings
    }

    // Track video playback position
    LaunchedEffect(isPlaying, queue, currentIdx) {
        while (isPlaying) {
            videoPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            delay(80)
        }
    }

    fun inspectAndLoadUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            val items = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    runCatching {
                        val mime = context.contentResolver.getType(uri) ?: ""
                        val isVid = mime.startsWith("video/") || uri.toString().lowercase().let {
                            it.endsWith(".mp4") || it.endsWith(".mov") || it.endsWith(".mkv") || it.endsWith(".webm")
                        }
                        if (isVid) {
                            val r = MediaMetadataRetriever()
                            r.setDataSource(context, uri)
                            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1280
                            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 720
                            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 1000L
                            r.release()
                            val (fw, fh) = if (rot == 90 || rot == 270) h to w else w to h
                            MediaQueueItem(uri, true, fw, fh, dur)
                        } else {
                            val bmp = MediaExporter.loadBitmapOriented(context, uri, maxSide = 1280)
                            val item = MediaQueueItem(uri, false, bmp.width, bmp.height, 0L)
                            bmp.recycle()
                            item
                        }
                    }.getOrNull()
                }
            }
            if (items.isNotEmpty()) {
                queue = items
                currentIdx = 0
                lastExportedUri = null
            }
        }
    }

    LaunchedEffect(incomingUris) {
        if (incomingUris.isNotEmpty()) {
            inspectAndLoadUris(incomingUris)
            onConsumeIncoming()
        }
    }

    // Bind current queue item to GLSurfaceView / ExoPlayer
    val currentItem = queue.getOrNull(currentIdx)
    LaunchedEffect(currentItem, previewViewRef) {
        val pv = previewViewRef ?: return@LaunchedEffect
        if (currentItem == null) {
            exoPlayer.stop()
            isPlaying = false
            return@LaunchedEffect
        }
        if (currentItem.isVideo) {
            exoPlayer.setMediaItem(MediaItem.fromUri(currentItem.uri))
            exoPlayer.prepare()
            exoPlayer.volume = if (isMuted) 0f else 1f
            exoPlayer.playWhenReady = true
            isPlaying = true
            pv.showVideo(currentItem.width, currentItem.height)
        } else {
            exoPlayer.stop()
            isPlaying = false
            val bmp = withContext(Dispatchers.IO) {
                MediaExporter.loadBitmapOriented(context, currentItem.uri, maxSide = 1280)
            }
            pv.showPhoto(bmp, bmp.width, bmp.height)
        }
    }

    val mediaPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(20)
    ) { uris ->
        if (uris.isNotEmpty()) inspectAndLoadUris(uris)
    }

    fun shareUri(uri: Uri, isVideo: Boolean) {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = if (isVideo) "video/mp4" else "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(shareIntent, "Share RetroCam Media"))
    }

    fun runExport(batch: Boolean) {
        if (queue.isEmpty() || isExporting) return
        val targets = if (batch) queue else listOfNotNull(currentItem)
        cancelFlag.set(false)
        isExporting = true
        exportProgress = 0f

        scope.launch {
            var exportedUri: Uri? = null
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    targets.forEachIndexed { i, item ->
                        if (cancelFlag.get()) error("Cancelled")
                        if (item.isVideo) {
                            exportedUri = MediaExporter.exportVideo(
                                context, item.uri, settings,
                                onProgress = { p ->
                                    exportProgress = (i + p) / targets.size
                                },
                                cancelled = cancelFlag,
                            )
                        } else {
                            exportedUri = MediaExporter.exportPhoto(context, item.uri, settings)
                            exportProgress = (i + 1f) / targets.size
                        }
                    }
                }
            }
            isExporting = false
            result.onSuccess {
                lastExportedUri = exportedUri
                statusMessage = if (targets.size > 1) {
                    "Saved ${targets.size} items to Gallery!"
                } else {
                    "Saved to Gallery!"
                }
            }.onFailure { err ->
                statusMessage = if (cancelFlag.get()) "Export cancelled" else "Export error: ${err.message}"
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("RetroCam", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        if (currentItem != null) {
                            Text(
                                "${currentIdx + 1}/${queue.size} · ${currentItem.width}×${currentItem.height}" +
                                    if (currentItem.isVideo) " · Video" else " · Photo",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                actions = {
                    if (queue.size > 1) {
                        IconButton(onClick = { if (currentIdx > 0) currentIdx-- }, enabled = currentIdx > 0) {
                            Icon(Icons.Default.ChevronLeft, contentDescription = "Previous")
                        }
                        IconButton(onClick = { if (currentIdx < queue.lastIndex) currentIdx++ }, enabled = currentIdx < queue.lastIndex) {
                            Icon(Icons.Default.ChevronRight, contentDescription = "Next")
                        }
                    }
                    IconButton(onClick = {
                        mediaPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                    }) {
                        Icon(Icons.Default.AddPhotoAlternate, contentDescription = "Pick Media")
                    }
                    if (lastExportedUri != null && currentItem != null) {
                        IconButton(onClick = { shareUri(lastExportedUri!!, currentItem.isVideo) }) {
                            Icon(Icons.Default.Share, contentDescription = "Share Exported")
                        }
                    }
                    Button(
                        onClick = { runExport(batch = queue.size > 1) },
                        enabled = currentItem != null && !isExporting,
                        modifier = Modifier.padding(end = 8.dp),
                    ) {
                        Text(if (queue.size > 1) "Save All" else "Save")
                    }
                },
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(MaterialTheme.colorScheme.background)
        ) {
            // Preview Area
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(10.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFFE2E8F0))
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onPress = {
                                holdOriginal = true
                                tryAwaitRelease()
                                holdOriginal = false
                            }
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (currentItem == null) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(56.dp), tint = Color(0xFF64748B))
                        Text("Pick or Share a Photo or Video", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                        Text("iPhone 4 · 4S · 5 & Classic Instagram Filters", fontSize = 13.sp, color = Color(0xFF64748B))
                        Button(onClick = {
                            mediaPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                        }) {
                            Text("Open Gallery")
                        }
                    }
                } else {
                    AndroidView(
                        factory = { ctx ->
                            RetroPreviewSurfaceView(ctx) { surf ->
                                exoPlayer.setVideoSurface(surf)
                            }.also { previewViewRef = it }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                    Surface(
                        color = Color.Black.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(10.dp),
                    ) {
                        Text(
                            if (holdOriginal) "ORIGINAL" else "HOLD TO COMPARE",
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            // Video Playback Bar
            if (currentItem?.isVideo == true) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                ) {
                    IconButton(onClick = {
                        if (isPlaying) {
                            exoPlayer.pause(); isPlaying = false
                        } else {
                            exoPlayer.play(); isPlaying = true
                        }
                    }) {
                        Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = "Play/Pause")
                    }
                    Slider(
                        value = videoPositionMs.toFloat(),
                        onValueChange = {
                            videoPositionMs = it.toLong()
                            exoPlayer.seekTo(videoPositionMs)
                        },
                        valueRange = 0f..currentItem.durationMs.coerceAtLeast(100L).toFloat(),
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = {
                        isMuted = !isMuted
                        exoPlayer.volume = if (isMuted) 0f else 1f
                    }) {
                        Icon(if (isMuted) Icons.Default.VolumeOff else Icons.Default.VolumeUp, contentDescription = "Mute")
                    }
                }
            }

            // Export Progress / Status Banner
            if (isExporting) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                ) {
                    LinearProgressIndicator(progress = { exportProgress }, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    TextButton(onClick = { cancelFlag.set(true) }) { Text("Cancel") }
                }
            } else if (statusMessage != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp),
                ) {
                    Text(statusMessage!!, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                    if (lastExportedUri != null && currentItem != null) {
                        TextButton(onClick = { shareUri(lastExportedUri!!, currentItem.isVideo) }) {
                            Text("Share")
                        }
                    }
                }
            }

            // Controls Panel
            Surface(
                tonalElevation = 2.dp,
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(bottom = 10.dp)) {
                    TabRow(selectedTabIndex = selectedTab) {
                        Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("Filters") })
                        Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("iPhone") })
                        Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("Optics") })
                    }

                    when (selectedTab) {
                        0 -> {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    InstagramFilter.entries.forEach { flt ->
                                        FilterChip(
                                            selected = settings.filter == flt,
                                            onClick = {
                                                settings = settings.copy(
                                                    filter = flt,
                                                    vignetteAmount = maxOf(settings.camera.defaultVignette, flt.recommendedVignette),
                                                )
                                            },
                                            label = { Text(flt.displayName) },
                                        )
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                LabeledSlider("Filter Intensity", settings.filterIntensity, 0f..100f) {
                                    settings = settings.copy(filterIntensity = it)
                                }
                                LabeledSlider("Before | After Wipe", settings.splitPosition * 100f, 0f..100f) {
                                    settings = settings.copy(splitPosition = it / 100f)
                                }
                            }
                        }
                        1 -> {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    CameraEra.entries.forEach { cam ->
                                        FilterChip(
                                            selected = settings.camera == cam,
                                            onClick = {
                                                settings = settings.copy(
                                                    camera = cam,
                                                    grainAmount = cam.defaultGrain,
                                                    bloomAmount = cam.defaultBloom,
                                                    vignetteAmount = maxOf(cam.defaultVignette, settings.filter.recommendedVignette),
                                                )
                                            },
                                            label = { Text(cam.exifModel) },
                                        )
                                    }
                                }
                                Text(settings.camera.description, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    AspectMode.entries.forEach { asp ->
                                        FilterChip(
                                            selected = settings.aspectMode == asp,
                                            onClick = { settings = settings.copy(aspectMode = asp) },
                                            label = { Text(asp.displayName) },
                                        )
                                    }
                                }
                            }
                        }
                        2 -> {
                            Column(
                                modifier = Modifier
                                    .heightIn(max = 220.dp)
                                    .verticalScroll(rememberScrollState())
                                    .padding(12.dp),
                            ) {
                                LabeledSlider("Sensor Grain", settings.grainAmount, 0f..100f) {
                                    settings = settings.copy(grainAmount = it)
                                }
                                LabeledSlider("Optical Vignette", settings.vignetteAmount, 0f..100f) {
                                    settings = settings.copy(vignetteAmount = it)
                                }
                                LabeledSlider("Highlight Bloom", settings.bloomAmount, 0f..100f) {
                                    settings = settings.copy(bloomAmount = it)
                                }
                                LabeledSlider("JPEG Quality", settings.jpegQuality.toFloat(), 65f..98f) {
                                    settings = settings.copy(jpegQuality = it.toInt())
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = settings.whiteBorder, onCheckedChange = { settings = settings.copy(whiteBorder = it) })
                                    Text("White Polaroid Border", fontSize = 13.sp)
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = settings.writeIphoneExif, onCheckedChange = { settings = settings.copy(writeIphoneExif = it) })
                                    Text("Write Apple iPhone EXIF", fontSize = 13.sp)
                                }
                                TextButton(onClick = {
                                    val c = settings.camera
                                    settings = RetroSettings(
                                        camera = c,
                                        filter = settings.filter,
                                        aspectMode = settings.aspectMode,
                                        grainAmount = c.defaultGrain,
                                        bloomAmount = c.defaultBloom,
                                        vignetteAmount = maxOf(c.defaultVignette, settings.filter.recommendedVignette),
                                    )
                                }) {
                                    Text("Reset Defaults")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, fontSize = 12.sp, modifier = Modifier.width(120.dp))
        Slider(value = value, onValueChange = onValueChange, valueRange = range, modifier = Modifier.weight(1f))
        Text("${value.toInt()}%", fontSize = 12.sp, modifier = Modifier.width(38.dp))
    }
}
