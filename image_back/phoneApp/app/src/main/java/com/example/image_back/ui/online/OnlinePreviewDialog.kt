package com.example.image_back.ui.online

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.example.image_back.data.media.OnlineMediaSession
import com.example.image_back.domain.MediaKind
import com.example.image_back.domain.OnlineMedia
import com.example.image_back.util.formatBytes
import com.example.image_back.util.formatDateTime
import com.example.image_back.util.formatDuration
import kotlinx.coroutines.delay

/**
 * Full-screen read-only preview for an online original. No button in this
 * dialog writes a local file except the explicit "save original" action, whose
 * confirm dialog is owned by OnlineLibraryScreen.
 */
@Composable
fun OnlinePreviewDialog(
    item: OnlineMedia,
    images: List<OnlineMedia>,
    albumName: String,
    session: OnlineMediaSession,
    saveEnabled: Boolean,
    hasMoreMediaPages: Boolean,
    loadingMoreMedia: Boolean,
    onLoadMoreMedia: () -> Unit,
    onDismiss: () -> Unit,
    onSaveOriginal: (OnlineMedia) -> Unit,
) {
    var chromeVisible by remember { mutableStateOf(true) }
    val isImage = item.mediaKind == MediaKind.IMAGE
    val imagePages = remember(images, item.mediaId, isImage) {
        if (isImage) images.filter { it.mediaKind == MediaKind.IMAGE }.ifEmpty { listOf(item) } else emptyList()
    }
    val pagedItems = if (isImage) imagePages else listOf(item)
    val pagerState = rememberPagerState(
        initialPage = if (isImage) previewPageFor(imagePages, item.mediaId) else 0,
        pageCount = { pagedItems.size },
    )
    val current = pagedItems.getOrElse(pagerState.currentPage) { item }
    LaunchedEffect(
        isImage,
        chromeVisible,
        pagerState.settledPage,
        imagePages.size,
        hasMoreMediaPages,
        loadingMoreMedia,
    ) {
        if (isImage && !chromeVisible && hasMoreMediaPages && !loadingMoreMedia &&
            pagerState.settledPage == imagePages.lastIndex
        ) {
            onLoadMoreMedia()
        }
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Color(0xFF0B1520))
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            if (chromeVisible) {
                Row(
                    Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭在线预览", tint = Color.White)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            current.originalName,
                            color = Color.White,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "$albumName · ${current.mediaKind.label} · ${formatBytes(current.sizeBytes)}" +
                                if (current.mediaKind == MediaKind.VIDEO && current.durationMs != null) {
                                    " · ${formatDuration(current.durationMs)}"
                                } else "",
                            color = Color.White.copy(alpha = 0.68f),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Surface(
                        color = Color.White.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.padding(end = 8.dp),
                    ) {
                        Text(
                            "在线只读",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                        )
                    }
                }
            }
            Box(
                Modifier.weight(1f).fillMaxWidth().background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                if (isImage) {
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxSize(),
                        userScrollEnabled = !chromeVisible,
                        key = { page -> imagePages[page].mediaId },
                    ) { page ->
                        OnlineZoomableImage(
                            item = imagePages[page],
                            session = session,
                            onTap = { chromeVisible = !chromeVisible },
                        )
                    }
                } else {
                    OnlineVideoStage(current, session)
                }
            }
            if (chromeVisible) {
                Column(
                    Modifier.fillMaxWidth().background(Color(0xFF132130)).padding(horizontal = 18.dp, vertical = 12.dp),
                ) {
                    Text(
                        if (current.mediaKind == MediaKind.VIDEO) {
                            "视频按需缓冲播放，不先下载整段。设备不支持该编码时仍可保存原文件。"
                        } else {
                            current.dateAddedMs?.let { "媒体记录时间：${formatDateTime(it)}。可双指缩放查看。" }
                                ?: "原图按需读取，可双指缩放查看。"
                        },
                        color = Color.White.copy(alpha = 0.72f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(9.dp))
                    Button(
                        onClick = { onSaveOriginal(current) },
                        enabled = saveEnabled,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("保存原文件到手机")
                    }
                }
            }
        }
    }
}

@Composable
private fun OnlineZoomableImage(
    item: OnlineMedia,
    session: OnlineMediaSession,
    onTap: () -> Unit,
) {
    val context = LocalContext.current
    val scaleState = remember(item.mediaId) { mutableFloatStateOf(1f) }
    var scale by scaleState
    var offset by remember(item.mediaId) { mutableStateOf(Offset.Zero) }
    var boxSize by remember(item.mediaId) { mutableStateOf(IntSize.Zero) }
    var loading by remember(item.mediaId) { mutableStateOf(true) }
    var failed by remember(item.mediaId) { mutableStateOf(false) }
    var attempt by remember(item.mediaId) { mutableIntStateOf(0) }
    val gesture = rememberTransformableState { zoomChange, panChange, _ ->
        val next = (scale * zoomChange).coerceIn(1f, 5f)
        val maxX = ((next - 1f) * boxSize.width) / 2f
        val maxY = ((next - 1f) * boxSize.height) / 2f
        offset = if (next <= 1f) Offset.Zero else Offset(
            (offset.x + panChange.x).coerceIn(-maxX, maxX),
            (offset.y + panChange.y).coerceIn(-maxY, maxY),
        )
        scale = next
    }
    LaunchedEffect(item.mediaId, failed, attempt) {
        if (failed && attempt < ORIGINAL_IMAGE_RETRY_LIMIT) {
            delay(250L * (attempt + 1))
            attempt += 1
            failed = false
            loading = true
        }
    }
    Box(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { boxSize = it }
            // At 1x, one-finger pans belong to the pager. Once zoomed, the
            // image consumes pans so the user can inspect the enlarged photo.
            .transformable(gesture, canPan = { scaleState.floatValue > 1f })
            .pointerInput(item.mediaId) { detectTapGestures(onTap = { onTap() }) },
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            // The original loader is configured with disk caching disabled.
            model = ImageRequest.Builder(context)
                .data(item.contentUrl)
                .memoryCacheKey("${item.mediaId}:$attempt")
                .build(),
            imageLoader = session.originals,
            contentDescription = "在线图片：${item.originalName}，可双指缩放",
            contentScale = ContentScale.Fit,
            onLoading = { loading = true; failed = false },
            onSuccess = { loading = false; failed = false },
            onError = {
                loading = false
                failed = true
            },
            modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            },
        )
        if (loading) {
            CircularProgressIndicator(color = Color.White, modifier = Modifier.size(34.dp), strokeWidth = 3.dp)
        }
        if (failed) {
            OnlinePreviewFailure("无法显示这张在线图片", "可能原文件已不可读取或网络中断。刷新在线图集后可重试。")
        }
    }
}

private const val ORIGINAL_IMAGE_RETRY_LIMIT = 2

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun OnlineVideoStage(item: OnlineMedia, session: OnlineMediaSession) {
    val context = LocalContext.current
    var error by remember(item.mediaId) { mutableStateOf<String?>(null) }
    var buffering by remember(item.mediaId) { mutableStateOf(true) }
    val player = remember(item.mediaId, item.contentUrl) {
        session.newPlayer(context).also { p ->
            p.setMediaItem(ExoMediaItem.fromUri(item.contentUrl))
            p.prepare()
            p.playWhenReady = true
        }
    }
    DisposableEffect(player, item.mediaId) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                buffering = playbackState == Player.STATE_BUFFERING
            }
            override fun onPlayerError(e: PlaybackException) {
                buffering = false
                error = "无法在线播放这段视频。设备可能不支持该编码；原文件仍可保存到手机。"
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player
                    useController = true
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    keepScreenOn = true
                    setShutterBackgroundColor(AndroidColor.BLACK)
                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                }
            },
            update = { it.player = player },
            modifier = Modifier.fillMaxSize(),
        )
        if (buffering && error == null) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = Color.White, modifier = Modifier.size(34.dp), strokeWidth = 3.dp)
                Spacer(Modifier.height(9.dp))
                Text("正在从服务器缓冲…", color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.labelSmall)
            }
        }
        if (error != null) {
            OnlinePreviewFailure("无法在线播放", error!!)
        }
    }
}

@Composable
private fun OnlinePreviewFailure(title: String, message: String) {
    Surface(
        color = Color.Black.copy(alpha = 0.72f),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.padding(24.dp),
    ) {
        Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = Color(0xFFFFD6D0), modifier = Modifier.size(32.dp))
            Spacer(Modifier.height(8.dp))
            Text(title, color = Color.White, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Spacer(Modifier.height(4.dp))
            Text(message, color = Color.White.copy(alpha = 0.78f), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        }
    }
}
