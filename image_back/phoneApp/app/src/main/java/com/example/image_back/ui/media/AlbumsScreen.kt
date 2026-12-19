package com.example.image_back.ui.media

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
import coil3.ImageLoader
import com.example.image_back.domain.AlbumSummary
import com.example.image_back.domain.MediaKind
import com.example.image_back.ui.components.EmptyState
import com.example.image_back.ui.components.MediaThumbnail
import com.example.image_back.ui.components.PageHeader
import com.example.image_back.ui.components.ToneBanner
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
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 32.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            PageHeader(
                kicker = "LOCAL LIBRARY · 本机图库",
                title = "照片备份",
                subtitle = "只在你的确认下开始。图片与视频保留原始字节，不压缩、不改名。",
                trailing = {
                    IconButton(onClick = onRefresh, enabled = !state.refreshing && !state.loading) {
                        if (state.refreshing) {
                            CircularProgressIndicator(modifier = Modifier.size(21.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Rounded.Refresh, contentDescription = "刷新图集")
                        }
                    }
                },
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.primaryContainer) {
                        Row(
                            Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                Icons.Rounded.CloudDone,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            Text(
                                "服务器已连接",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "已发现 ${state.albums.size} 个图集 · ${state.allItems.size} 项媒体",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                    Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 1.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("系统图集", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    Text(
                        "按图集逐项选择或输入数量",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(state.albums, key = { it.name }) { album ->
                AlbumCard(album, imageLoader, onOpenAlbum)
            }
        }
    }
}

@Composable
private fun PermissionOnboarding(onRequestPermissions: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            shape = RoundedCornerShape(32.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(width = 240.dp, height = 186.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .size(122.dp)
                        .clip(RoundedCornerShape(28.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.PhotoLibrary,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(62.dp),
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 30.dp, bottom = 24.dp).size(54.dp),
                    shadowElevation = 2.dp,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Rounded.VideoLibrary,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(26.dp))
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
private fun AlbumCard(album: AlbumSummary, loader: ImageLoader, onOpen: (String) -> Unit) {
    Surface(
        onClick = { onOpen(album.name) },
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        shadowElevation = 0.5.dp,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = "打开图集 ${album.name}，共 ${album.mediaCount} 项" },
    ) {
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(1.08f)) {
                val cover = album.cover
                if (cover != null) {
                    MediaThumbnail(
                        item = cover,
                        loader = loader,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant))
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                0.62f to Color.Transparent,
                                1f to Color.Black.copy(alpha = 0.44f),
                            ),
                        ),
                )
                Surface(
                    shape = RoundedCornerShape(50),
                    color = Color.Black.copy(alpha = 0.52f),
                    modifier = Modifier.align(Alignment.BottomStart).padding(10.dp),
                ) {
                    Row(
                        Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            if (album.videoCount > 0) Icons.Rounded.VideoLibrary else Icons.Rounded.PhotoLibrary,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(14.dp),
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
            Column(Modifier.padding(start = 13.dp, end = 13.dp, top = 11.dp, bottom = 13.dp)) {
                Text(
                    album.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(5.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        buildList {
                            if (album.imageCount > 0) add("${album.imageCount} 张图片")
                            if (album.videoCount > 0) add("${album.videoCount} 段视频")
                        }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    formatBytes(album.totalBytes),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                )
            }
        }
    }
}
