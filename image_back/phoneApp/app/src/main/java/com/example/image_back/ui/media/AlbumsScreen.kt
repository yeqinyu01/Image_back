package com.example.image_back.ui.media

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.ImageLoader
import com.example.image_back.domain.AlbumSummary
import com.example.image_back.domain.MediaKind
import com.example.image_back.ui.components.EmptyState
import com.example.image_back.ui.components.MediaThumbnail
import com.example.image_back.ui.components.QingyunMoonButton
import com.example.image_back.ui.components.QingyunSparkle
import com.example.image_back.ui.components.ToneBanner
import com.example.image_back.ui.theme.LocalQingyunColors
import com.example.image_back.util.formatBytes

@Composable
fun AlbumsScreen(
    state: MediaUiState,
    imageLoader: ImageLoader,
    onOpenAlbum: (String) -> Unit,
    onRefresh: () -> Unit,
    onRequestPermissions: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 22.dp, bottom = 30.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(17.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            LibraryHeader(
                loading = state.loading,
                refreshing = state.refreshing,
                onRefresh = onRefresh,
            )
        }

        if (!state.permission.canReadAnything) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                PermissionOnboarding(onRequestPermissions)
            }
            return@LazyVerticalGrid
        }

        val accessNotice = accessNotice(state.permission.access)
        if (accessNotice != null) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                ToneBanner(
                    icon = Icons.Rounded.Info,
                    title = accessNotice.first,
                    message = accessNotice.third,
                    actionLabel = if (accessNotice.second) "调整授权" else null,
                    onAction = if (accessNotice.second) onRequestPermissions else null,
                )
            }
        }

        if (!state.serverReady) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                ToneBanner(
                    icon = Icons.Rounded.CloudOff,
                    title = "尚未连接后端",
                    message = "可以浏览系统图集。备份颜色和安全上传需要先在设置中保存服务器地址与访问令牌。",
                    actionLabel = "去设置",
                    onAction = onOpenSettings,
                    tone = MaterialTheme.colorScheme.secondary,
                )
            }
        } else {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(Modifier.padding(top = 1.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.68f),
                        border = BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.62f),
                        ),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                Icons.Rounded.CloudDone,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = LocalQingyunColors.current.accentDeep,
                            )
                            Text(
                                "服务器已连接",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "已发现 ${state.albums.size} 个图集 · ${state.allItems.size} 项媒体",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.92f),
                    )
                }
            }
        }

        if (state.loadError != null) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                ToneBanner(
                    icon = Icons.Rounded.CloudOff,
                    title = "未能读取图集",
                    message = state.loadError,
                    actionLabel = "重试",
                    onAction = onRefresh,
                    tone = MaterialTheme.colorScheme.error,
                )
            }
        }

        if (state.loading && state.albums.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 52.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(30.dp), strokeWidth = 3.dp)
                    Spacer(Modifier.height(12.dp))
                    Text("正在读取系统媒体库…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else if (state.albums.isEmpty() && state.loadError == null) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                EmptyState(
                    icon = Icons.Rounded.PhotoLibrary,
                    title = "这里还没有照片或视频",
                    message = emptyLibraryMessage(state),
                    actionLabel = "重新检查",
                    onAction = onRefresh,
                )
            }
        } else {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("我的图集", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                    Text(
                        "${state.albums.size} 个图集",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                FeaturedAlbumCard(
                    album = state.albums.first(),
                    loader = imageLoader,
                    onOpen = onOpenAlbum,
                )
            }
            items(state.albums.drop(1), key = { it.name }) { album ->
                AlbumCard(album, imageLoader, onOpenAlbum)
            }
        }
    }
}

@Composable
private fun LibraryHeader(
    loading: Boolean,
    refreshing: Boolean,
    onRefresh: () -> Unit,
) {
    val palette = LocalQingyunColors.current
    Box(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp)) {
        Column(Modifier.padding(top = 1.dp, end = 62.dp)) {
            Text(
                "轻云图库",
                style = MaterialTheme.typography.displayLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                QingyunSparkle(
                    modifier = Modifier.size(14.dp),
                    color = palette.accent,
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    "把每一帧喜欢的风景，轻轻收好。",
                    style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.55.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        QingyunMoonButton(
            onClick = onRefresh,
            contentDescription = "刷新图集",
            enabled = !refreshing && !loading,
            loading = refreshing || loading,
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 2.dp),
        )
    }
}

@Composable
private fun PermissionOnboarding(onRequestPermissions: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(228.dp), contentAlignment = Alignment.Center) {
            Surface(
                shape = CircleShape,
                color = LocalQingyunColors.current.accentSoft.copy(alpha = 0.62f),
                modifier = Modifier.size(190.dp),
            ) {}
            Surface(
                shape = RoundedCornerShape(40.dp),
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 10.dp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                modifier = Modifier.size(width = 148.dp, height = 128.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Rounded.PhotoLibrary,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(58.dp),
                    )
                }
            }
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 24.dp, bottom = 29.dp).size(54.dp),
                shadowElevation = 4.dp,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Rounded.VideoLibrary,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        Text("让原图，多一份安心", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(10.dp))
        Text(
            "仅通过系统媒体库读取你允许访问的图片和视频，用于预览和备份。不会遍历任意文件夹，也不会修改、压缩或改名你的原文件。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Spacer(Modifier.height(22.dp))
        Button(
            onClick = onRequestPermissions,
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) {
            Text("允许访问照片和视频")
        }
        Spacer(Modifier.height(12.dp))
        Text(
            "也可以只选择部分照片。未授权的项目不会显示，也不会被推断为已备份或未备份。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "原文件中的 EXIF、位置等信息会随原始字节保留在备份中。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
    }
}

private fun accessNotice(access: MediaAccess): Triple<String, Boolean, String>? = when (access) {
    MediaAccess.NONE, MediaAccess.FULL -> null
    MediaAccess.PARTIAL_SELECTED -> Triple(
        "仅显示你允许访问的照片和视频",
        true,
        "你可以继续浏览和备份当前范围内的媒体。未授权的项目不会出现在列表里，也不会被当作“未备份”或“已备份”。",
    )
    MediaAccess.LIMITED_BOTH -> Triple(
        "仅显示你允许访问的照片和视频",
        true,
        "当前只展示已授权的媒体。未授权的项目不会被推断为任何备份状态。",
    )
    MediaAccess.IMAGES_ONLY -> Triple(
        "目前只授权了图片",
        true,
        "你可以查看和备份已授权图片；视频尚未获得访问权限，因此不会显示或上传。",
    )
    MediaAccess.VIDEOS_ONLY -> Triple(
        "目前只授权了视频",
        true,
        "你可以查看和备份已授权视频；图片尚未获得访问权限，因此不会显示或上传。",
    )
}

private fun emptyLibraryMessage(state: MediaUiState): String = when (state.permission.access) {
    MediaAccess.IMAGES_ONLY -> "当前获准访问的图片为空。视频尚未授权；也可以重新调整访问范围。"
    MediaAccess.VIDEOS_ONLY -> "当前获准访问的视频为空。图片尚未授权；也可以重新调整访问范围。"
    MediaAccess.PARTIAL_SELECTED, MediaAccess.LIMITED_BOTH ->
        "当前只授权了部分照片或视频，这些项目中还没有可读取的内容。可以调整授权范围后再检查。"
    else -> "系统媒体库中还没有可读取的照片或视频。拍摄或保存媒体后，点右上角刷新。"
}

@Composable
private fun AlbumCountBadge(album: AlbumSummary, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = Color(0xFF142333).copy(alpha = 0.56f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                if (album.videoCount > 0) Icons.Rounded.VideoLibrary else Icons.Rounded.PhotoLibrary,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(15.dp),
            )
            Text(
                "${album.mediaCount} 项",
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun AlbumCoverPlaceholder(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.background(
            Brush.linearGradient(
                listOf(
                    Color(0xFFD6E7F8),
                    Color(0xFFF0E8DA),
                ),
            ),
        ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Rounded.PhotoLibrary,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.72f),
            modifier = Modifier.size(50.dp),
        )
    }
}

@Composable
private fun AlbumMeta(album: AlbumSummary) {
    Text(
        buildList {
            if (album.imageCount > 0) add("${album.imageCount} 张图片")
            if (album.videoCount > 0) add("${album.videoCount} 段视频")
        }.joinToString(" · "),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    Spacer(Modifier.height(3.dp))
    Text(
        formatBytes(album.totalBytes),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.82f),
    )
}

@Composable
private fun FeaturedAlbumCard(album: AlbumSummary, loader: ImageLoader, onOpen: (String) -> Unit) {
    Surface(
        onClick = { onOpen(album.name) },
        shape = RoundedCornerShape(32.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        shadowElevation = 10.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = "打开图集 ${album.name}，共 ${album.mediaCount} 项" },
    ) {
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(1.68f)) {
                val cover = album.cover
                if (cover != null) {
                    MediaThumbnail(
                        item = cover,
                        loader = loader,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    AlbumCoverPlaceholder(Modifier.fillMaxSize())
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                0.54f to Color.Transparent,
                                1f to Color(0xFF142333).copy(alpha = 0.58f),
                            ),
                        ),
                )
                AlbumCountBadge(
                    album,
                    Modifier.align(Alignment.BottomStart).padding(14.dp),
                )
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 15.dp, bottom = 17.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        album.name,
                        style = MaterialTheme.typography.headlineSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    AlbumMeta(album)
                }
                Spacer(Modifier.width(12.dp))
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowForward,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AlbumCard(album: AlbumSummary, loader: ImageLoader, onOpen: (String) -> Unit) {
    Surface(
        onClick = { onOpen(album.name) },
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        shadowElevation = 8.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.50f)),
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = "打开图集 ${album.name}，共 ${album.mediaCount} 项" },
    ) {
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(1.04f)) {
                val cover = album.cover
                if (cover != null) {
                    MediaThumbnail(
                        item = cover,
                        loader = loader,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    AlbumCoverPlaceholder(Modifier.fillMaxSize())
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                0.62f to Color.Transparent,
                                1f to Color(0xFF142333).copy(alpha = 0.50f),
                            ),
                        ),
                )
                AlbumCountBadge(
                    album,
                    Modifier.align(Alignment.BottomStart).padding(11.dp),
                )
            }
            Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 14.dp)) {
                Text(
                    album.name,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontSize = 18.sp,
                        lineHeight = 24.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                AlbumMeta(album)
            }
        }
    }
}
