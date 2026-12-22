package com.example.image_back.ui.online

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Collections
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.example.image_back.data.local.RestoreItemEntity
import com.example.image_back.data.local.RestoreTaskWithItems
import com.example.image_back.data.media.OnlineMediaSession
import com.example.image_back.domain.MediaKind
import com.example.image_back.domain.OnlineAlbum
import com.example.image_back.domain.OnlineFailure
import com.example.image_back.domain.OnlineFailureKind
import com.example.image_back.domain.OnlineMedia
import com.example.image_back.domain.OnlineSaveOrigin
import com.example.image_back.domain.OnlineSaveRequest
import com.example.image_back.domain.RestoreItemState
import com.example.image_back.domain.RestoreTaskState
import com.example.image_back.domain.restoreProgress
import com.example.image_back.ui.components.EmptyState
import com.example.image_back.ui.components.PageHeader
import com.example.image_back.ui.components.ToneBanner
import com.example.image_back.util.formatBytes
import com.example.image_back.util.formatDuration

@Composable
fun OnlineLibraryScreen(
    state: OnlineLibraryUiState,
    onRefreshAlbums: () -> Unit,
    onLoadMoreAlbums: () -> Unit,
    onOpenAlbum: (OnlineAlbum) -> Unit,
    onCloseAlbum: () -> Unit,
    onRefreshAlbum: () -> Unit,
    onLoadMoreMedia: () -> Unit,
    onOpenPreview: (String) -> Unit,
    onClosePreview: () -> Unit,
    onSaveSingle: (OnlineMedia) -> Unit,
    onSaveAlbum: () -> Unit,
    onDismissSave: () -> Unit,
    onConfirmSave: () -> Unit,
    onOpenSettings: () -> Unit,
    onRetryRestore: (String) -> Unit,
    onResumeRestore: (String) -> Unit,
    onCancelRestore: (String) -> Unit,
    onDismissRestore: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(enabled = state.selectedAlbumId != null) { onCloseAlbum() }
    if (state.selectedAlbumId != null) {
        OnlineAlbumDetailScreen(
            state = state,
            onBack = onCloseAlbum,
            onRefresh = onRefreshAlbum,
            onLoadMore = onLoadMoreMedia,
            onOpenPreview = onOpenPreview,
            onSaveAlbum = onSaveAlbum,
            onOpenSettings = onOpenSettings,
            onRetryRestore = onRetryRestore,
            onResumeRestore = onResumeRestore,
            onCancelRestore = onCancelRestore,
            onDismissRestore = onDismissRestore,
            modifier = modifier,
        )
    } else {
        OnlineAlbumsScreen(
            state = state,
            onRefresh = onRefreshAlbums,
            onLoadMore = onLoadMoreAlbums,
            onOpenAlbum = onOpenAlbum,
            onOpenSettings = onOpenSettings,
            onRetryRestore = onRetryRestore,
            onResumeRestore = onResumeRestore,
            onCancelRestore = onCancelRestore,
            onDismissRestore = onDismissRestore,
            modifier = modifier,
        )
    }

    val preview = state.previewMedia
    val session = state.mediaSession
    if (preview != null && session != null) {
        OnlinePreviewDialog(
            item = preview,
            albumName = state.selectedAlbum?.name.orEmpty(),
            session = session,
            saveEnabled = !state.preparingSave && !state.confirmingSave,
            onDismiss = onClosePreview,
            onSaveOriginal = { onSaveSingle(preview) },
        )
    }
    state.saveConfirmation?.let { request ->
        SaveConfirmationDialog(
            request = request,
            saving = state.confirmingSave,
            onDismiss = onDismissSave,
            onConfirm = onConfirmSave,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OnlineAlbumsScreen(
    state: OnlineLibraryUiState,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenAlbum: (OnlineAlbum) -> Unit,
    onOpenSettings: () -> Unit,
    onRetryRestore: (String) -> Unit,
    onResumeRestore: (String) -> Unit,
    onCancelRestore: (String) -> Unit,
    onDismissRestore: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    PullToRefreshBox(
        isRefreshing = state.albumsRefreshing,
        onRefresh = onRefresh,
        modifier = modifier.fillMaxSize(),
    ) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 22.dp, bottom = 30.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(17.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                PageHeader(
                    kicker = "ONLINE LIBRARY · 服务端图库",
                    title = "在线图库",
                    subtitle = "本地删掉，也回来看看。这里只读展示服务端可读取的已校验副本；仅连接当前局域网服务器时可用。",
                    trailing = {
                        IconButton(onClick = onRefresh, enabled = !state.albumsLoading && !state.albumsRefreshing) {
                            if (state.albumsLoading || state.albumsRefreshing) {
                                CircularProgressIndicator(modifier = Modifier.size(21.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Rounded.Refresh, contentDescription = "刷新在线图库")
                            }
                        }
                    },
                )
            }
            if (state.configured == false) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    EmptyState(
                        icon = Icons.Rounded.CloudOff,
                        title = "先连接你的服务器",
                        message = "在线图库只从服务端读取。请到设置填写并保存局域网服务器地址与访问令牌；本地相册权限不影响这里。",
                        actionLabel = "去设置",
                        onAction = onOpenSettings,
                    )
                }
                return@LazyVerticalGrid
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                ToneBanner(
                    icon = Icons.Rounded.Info,
                    title = "在线只读，不等于全部备齐",
                    message = "能在这里看到，只说明至少一个已校验副本现在可读。查看和播放不会保存到手机，也不会改变本地图集颜色；只有你点“保存到手机”并确认后才写入系统图集。",
                )
            }
            state.visibleRestore?.let { restore ->
                item(span = { GridItemSpan(maxLineSpan) }) {
                    OnlineRestoreCard(
                        task = restore,
                        onRetry = { onRetryRestore(restore.task.localId) },
                        onResume = { onResumeRestore(restore.task.localId) },
                        onCancel = { onCancelRestore(restore.task.localId) },
                        onDismiss = { onDismissRestore(restore.task.localId) },
                    )
                }
            }
            val error = state.albumsError
            if (error != null && state.albums.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    OnlineFailureBanner(error, onRefresh, onOpenSettings)
                }
            }
            if (state.albumsLoading && state.albums.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    LoadingBlock("正在读取服务端在线图集…")
                }
                return@LazyVerticalGrid
            }
            if (error != null && state.albums.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    OnlineFailureEmpty(error, onRefresh, onOpenSettings)
                }
                return@LazyVerticalGrid
            }
            if (state.albums.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    EmptyState(
                        icon = Icons.Rounded.Collections,
                        title = "还没有可在线查看的媒体",
                        message = if (state.albumsLoaded) {
                            "只有至少有一个当前可读取已校验正式副本的媒体才会出现在这里。上传未完成、暂存、失败或人工拷入的未登记文件不显示。"
                        } else {
                            "正在等待服务端返回在线图集。"
                        },
                        actionLabel = "重新读取",
                        onAction = onRefresh,
                    )
                }
                return@LazyVerticalGrid
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("服务端图集", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                    Text(
                        "共 ${state.albums.size} 个 · 下拉可刷新",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(state.albums, key = { it.albumId }) { album ->
                OnlineAlbumCard(album, state.mediaSession) { onOpenAlbum(album) }
            }
            if (state.albumsCursor != null) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    if (state.albumsLoadingMore) {
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 10.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("加载更多图集…", style = MaterialTheme.typography.bodySmall)
                        }
                    } else if (state.albumsError == null) {
                        LaunchedEffect(state.albumsCursor, state.albums.size) { onLoadMore() }
                        OutlinedButton(onClick = onLoadMore, modifier = Modifier.fillMaxWidth()) {
                            Text("加载更多图集")
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OnlineAlbumDetailScreen(
    state: OnlineLibraryUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenPreview: (String) -> Unit,
    onSaveAlbum: () -> Unit,
    onOpenSettings: () -> Unit,
    onRetryRestore: (String) -> Unit,
    onResumeRestore: (String) -> Unit,
    onCancelRestore: (String) -> Unit,
    onDismissRestore: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val album = state.selectedAlbum
    PullToRefreshBox(
        isRefreshing = state.mediaRefreshing,
        onRefresh = onRefresh,
        modifier = modifier.fillMaxSize(),
    ) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 34.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 5.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回在线图集列表")
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                album?.name ?: "在线图集",
                                style = MaterialTheme.typography.headlineSmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                album?.let {
                                    "${it.availableCount} 项可查看 · 图片 ${it.imageCount} · 视频 ${it.videoCount} · ${formatBytes(it.totalBytes)}"
                                } ?: "正在读取图集…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = onRefresh, enabled = !state.mediaLoading && !state.mediaRefreshing) {
                            if (state.mediaLoading || state.mediaRefreshing) {
                                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Rounded.Refresh, contentDescription = "刷新当前在线图集")
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = onSaveAlbum,
                        enabled = album != null && !state.preparingSave && !state.confirmingSave &&
                            state.media.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (state.preparingSave) {
                            CircularProgressIndicator(
                                Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("正在准备完整保存清单…")
                        } else {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("保存整个图集到手机")
                        }
                    }
                    Text(
                        "逐个保存原始文件，不打包 ZIP。保存前会再让你确认数量、大小与占用空间。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp, start = 4.dp, end = 4.dp),
                    )
                }
            }
            state.visibleRestore?.let { restore ->
                if (restore.task.albumId == state.selectedAlbumId) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        OnlineRestoreCard(
                            task = restore,
                            onRetry = { onRetryRestore(restore.task.localId) },
                            onResume = { onResumeRestore(restore.task.localId) },
                            onCancel = { onCancelRestore(restore.task.localId) },
                            onDismiss = { onDismissRestore(restore.task.localId) },
                            modifier = Modifier.padding(horizontal = 5.dp),
                        )
                    }
                }
            }
            val error = state.mediaError
            if (error != null && state.media.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.padding(horizontal = 5.dp)) {
                        OnlineFailureBanner(error, onRefresh, onOpenSettings)
                    }
                }
            }
            if (state.mediaLoading && state.media.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) { LoadingBlock("正在读取可在线查看的图片和视频…") }
                return@LazyVerticalGrid
            }
            if (error != null && state.media.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    OnlineFailureEmpty(error, onRefresh, onOpenSettings)
                }
                return@LazyVerticalGrid
            }
            if (state.media.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    EmptyState(
                        icon = Icons.Rounded.Collections,
                        title = "这个图集现在没有可查看项",
                        message = "可能文件已移动、所在磁盘不可用，或服务端只保存了未校验的文件。可在恢复后点刷新。",
                        actionLabel = "刷新当前图集",
                        onAction = onRefresh,
                    )
                }
                return@LazyVerticalGrid
            }
            items(state.media, key = { it.mediaId }) { item ->
                OnlineMediaTile(item, state.mediaSession) { onOpenPreview(item.mediaId) }
            }
            if (state.mediaCursor != null) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    if (state.mediaLoadingMore) {
                        LoadingBlock("加载更多媒体…", compact = true)
                    } else if (state.mediaError == null) {
                        LaunchedEffect(state.mediaCursor, state.media.size) { onLoadMore() }
                        OutlinedButton(onClick = onLoadMore, modifier = Modifier.fillMaxWidth()) {
                            Text("加载更多媒体")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OnlineAlbumCard(album: OnlineAlbum, session: OnlineMediaSession?, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .clickable(onClick = onClick)
            .semantics { contentDescription = "在线图集 ${album.name}，${album.availableCount} 项，图片 ${album.imageCount}，视频 ${album.videoCount}" },
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        shadowElevation = 8.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.50f)),
    ) {
        Column {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(1.08f)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.CloudDownload,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.32f),
                    modifier = Modifier.size(42.dp),
                )
                if (album.coverThumbnailUrl != null && session != null) {
                    AsyncImage(
                        model = album.coverThumbnailUrl,
                        imageLoader = session.thumbnails,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Surface(
                    modifier = Modifier.align(Alignment.TopStart).padding(9.dp),
                    shape = RoundedCornerShape(50),
                    color = Color.Black.copy(alpha = 0.52f),
                ) {
                    OnlineSourcePill()
                }
                Surface(
                    modifier = Modifier.align(Alignment.BottomStart).padding(11.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFF142333).copy(alpha = 0.56f),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
                ) {
                    Text(
                        "${album.availableCount} 项",
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
            Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        album.name,
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontSize = 18.sp,
                            lineHeight = 24.sp,
                        ),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "图片 ${album.imageCount} · 视频 ${album.videoCount} · ${formatBytes(album.totalBytes)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@Composable
private fun OnlineSourcePill() {
    Row(Modifier.padding(horizontal = 9.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.CloudDownload, contentDescription = null, tint = Color.White, modifier = Modifier.size(13.dp))
        Spacer(Modifier.width(4.dp))
        Text("在线", color = Color.White, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun OnlineMediaTile(item: OnlineMedia, session: OnlineMediaSession?, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .semantics {
                contentDescription = "${item.mediaKind.label}：${item.originalName}，${formatBytes(item.sizeBytes)}，点按在线查看"
            },
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                if (item.mediaKind == MediaKind.IMAGE) Icons.Rounded.Image else Icons.Rounded.Movie,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.32f),
                modifier = Modifier.size(36.dp),
            )
            if (session != null) {
                AsyncImage(
                    model = item.thumbnailUrl,
                    imageLoader = session.thumbnails,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (item.mediaKind == MediaKind.VIDEO) {
                Box(
                    Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.52f)) {
                        Icon(
                            Icons.Rounded.PlayArrow,
                            contentDescription = "播放视频",
                            tint = Color.White,
                            modifier = Modifier.padding(7.dp).size(26.dp),
                        )
                    }
                }
                item.durationMs?.let { duration ->
                    Surface(
                        modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp),
                        shape = RoundedCornerShape(7.dp),
                        color = Color.Black.copy(alpha = 0.58f),
                    ) {
                        Text(
                            formatDuration(duration),
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OnlineFailureBanner(
    failure: OnlineFailure,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val settings = failure.kind == OnlineFailureKind.AUTH
    val title = when (failure.kind) {
        OnlineFailureKind.AUTH -> "需要更新服务器访问令牌"
        OnlineFailureKind.NETWORK -> "无法连接在线图库"
        OnlineFailureKind.INCOMPATIBLE -> "当前服务版本不支持在线图库"
        OnlineFailureKind.UNAVAILABLE -> "服务端在线内容已变化"
        OnlineFailureKind.SERVER -> "服务器暂时无法读取在线图库"
        OnlineFailureKind.OTHER -> "未能刷新在线图库"
    }
    ToneBanner(
        icon = when (failure.kind) {
            OnlineFailureKind.NETWORK -> Icons.Rounded.WifiOff
            OnlineFailureKind.AUTH -> Icons.Rounded.Settings
            else -> Icons.Rounded.ErrorOutline
        },
        title = title,
        message = failure.message,
        actionLabel = if (settings) "去设置" else "重试",
        onAction = if (settings) onOpenSettings else onRetry,
        tone = MaterialTheme.colorScheme.error,
    )
}

@Composable
private fun OnlineFailureEmpty(
    failure: OnlineFailure,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(top = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        OnlineFailureBanner(failure, onRetry, onOpenSettings)
    }
}

@Composable
private fun LoadingBlock(text: String, compact: Boolean = false) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = if (compact) 10.dp else 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(30.dp), strokeWidth = 3.dp)
        Spacer(Modifier.height(11.dp))
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun OnlineRestoreCard(
    task: RestoreTaskWithItems,
    onRetry: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = runCatching { RestoreTaskState.valueOf(task.task.state) }.getOrDefault(RestoreTaskState.FAILED)
    val progress = restoreProgress(task.orderedItems)
    val failed = task.orderedItems.filter {
        it.state == RestoreItemState.FAILED.name || it.state == RestoreItemState.CONFLICT.name
    }
    val accent = when (state) {
        RestoreTaskState.RUNNING, RestoreTaskState.PAUSED_SYSTEM -> MaterialTheme.colorScheme.primary
        RestoreTaskState.COMPLETED -> MaterialTheme.colorScheme.primary
        RestoreTaskState.PARTIAL, RestoreTaskState.FAILED -> MaterialTheme.colorScheme.error
        RestoreTaskState.CANCELLED -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val label = when (state) {
        RestoreTaskState.RUNNING -> "保存中"
        RestoreTaskState.PAUSED_SYSTEM -> "已暂停 · 可继续"
        RestoreTaskState.COMPLETED -> "已全部保存"
        RestoreTaskState.PARTIAL -> "部分保存"
        RestoreTaskState.FAILED -> "保存未完成"
        RestoreTaskState.CANCELLED -> "已取消"
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(30.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        shadowElevation = 7.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (state.isActive) Icons.Rounded.CloudDownload else Icons.Rounded.Download,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(9.dp))
                Column(Modifier.weight(1f)) {
                    Text("保存到手机 · ${task.task.albumName}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("共 ${progress.total} 项 · ${formatBytes(progress.totalBytes)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Surface(shape = RoundedCornerShape(50), color = accent.copy(alpha = 0.12f)) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelSmall,
                        color = accent,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            LinearProgressIndicator(
                progress = { progress.percent / 100f },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)),
                color = accent,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                drawStopIndicator = {},
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("已保存 ${progress.saved}", style = MaterialTheme.typography.labelMedium)
                Text("已存在 ${progress.alreadyExists}", style = MaterialTheme.typography.labelMedium)
                if (progress.failed > 0) {
                    Text("失败 ${progress.failed}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                }
            }
            val current = task.orderedItems.firstOrNull { it.state == RestoreItemState.RUNNING.name }
            if (state == RestoreTaskState.RUNNING && current != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "正在保存：${current.originalName}（${formatBytes(current.receivedBytes)} / ${formatBytes(current.sizeBytes)}）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (state == RestoreTaskState.RUNNING && current == null) {
                Spacer(Modifier.height(6.dp))
                Text("正在校验大小和 SHA-256，验证完成后才发布到系统图集。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (task.task.lastError != null && state in setOf(RestoreTaskState.PARTIAL, RestoreTaskState.FAILED)) {
                Spacer(Modifier.height(6.dp))
                Text(task.task.lastError, style = MaterialTheme.typography.bodySmall, color = accent)
            }
            if (failed.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text("未保存项", style = MaterialTheme.typography.titleSmall)
                for (item in failed) {
                    Column(Modifier.fillMaxWidth().padding(top = 5.dp)) {
                        Text(item.originalName, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            item.errorMessage ?: item.errorCode ?: "保存未完成",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
            if (state == RestoreTaskState.COMPLETED) {
                Spacer(Modifier.height(8.dp))
                Text("已保存的原文件现在可离线查看；系统图集和本地图集按原有备份状态显示，保存本身不会把它们写绿。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
                when {
                    state == RestoreTaskState.RUNNING -> TextButton(onClick = onCancel) { Text("取消保存") }
                    state == RestoreTaskState.PAUSED_SYSTEM -> {
                        TextButton(onClick = onCancel) { Text("取消") }
                        Spacer(Modifier.width(4.dp))
                        Button(onClick = onResume, contentPadding = PaddingValues(horizontal = 14.dp)) { Text("继续") }
                    }
                    state.isRetryable -> {
                        if (progress.retryable > 0) {
                            TextButton(onClick = onDismiss) { Text("清除记录") }
                            Spacer(Modifier.width(4.dp))
                            Button(onClick = onRetry, contentPadding = PaddingValues(horizontal = 14.dp)) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("重试失败项")
                            }
                        } else {
                            TextButton(onClick = onDismiss) { Text("清除记录") }
                        }
                    }
                    else -> TextButton(onClick = onDismiss) { Text("清除记录") }
                }
            }
        }
    }
}

@Composable
private fun SaveConfirmationDialog(
    request: OnlineSaveRequest,
    saving: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val single = request.origin == OnlineSaveOrigin.SINGLE
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        icon = { Icon(Icons.Rounded.Download, contentDescription = null) },
        title = { Text(if (single) "保存这个原文件到手机？" else "保存整个在线图集到手机？") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (single) {
                    val item = request.items.single()
                    Text(item.originalName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "${item.mediaKind.label} · ${item.mimeType} · ${formatBytes(item.sizeBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        "${request.items.size} 项（图片 ${request.imageCount}、视频 ${request.videoCount}） · ${formatBytes(request.totalBytes)}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "逐个保存原始文件，不打包 ZIP。确认后新增的服务端项不会自动加入。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("会重新占用手机存储", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        Text(
                            "原文件将按原名写入匹配的“${request.albumName}”系统图集。完整校验大小与 SHA-256 后才会发布；同名同内容不重复，同名异内容不覆盖、不自动改名。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                Text(
                    "只保存到本机，不会修改服务端文件、备份颜色、任务或日志，也不会自动上传。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(onClick = onConfirm, enabled = !saving) {
                if (saving) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    Spacer(Modifier.width(7.dp))
                    Text("正在创建任务…")
                } else {
                    Text("确认保存")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !saving) { Text("先不保存") }
        },
    )
}
