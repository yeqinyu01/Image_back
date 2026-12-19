package com.example.image_back.ui.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

enum class MediaAccess {
    NONE,
    FULL,
    PARTIAL_SELECTED,
    IMAGES_ONLY,
    VIDEOS_ONLY,
    LIMITED_BOTH,
}

data class MediaPermissionSnapshot(
    val access: MediaAccess,
    val canReadImages: Boolean,
    val canReadVideos: Boolean,
) {
    val canReadAnything: Boolean get() = canReadImages || canReadVideos
}

object MediaPermissions {
    fun inspect(context: Context): MediaPermissionSnapshot {
        fun granted(permission: String): Boolean =
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val images = granted(Manifest.permission.READ_MEDIA_IMAGES)
            val videos = granted(Manifest.permission.READ_MEDIA_VIDEO)
            val selected = granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            return when {
                images && videos -> MediaPermissionSnapshot(MediaAccess.FULL, true, true)
                selected && images && !videos -> MediaPermissionSnapshot(MediaAccess.LIMITED_BOTH, true, true)
                selected && !images && videos -> MediaPermissionSnapshot(MediaAccess.LIMITED_BOTH, true, true)
                selected -> MediaPermissionSnapshot(MediaAccess.PARTIAL_SELECTED, true, true)
                images -> MediaPermissionSnapshot(MediaAccess.IMAGES_ONLY, true, false)
                videos -> MediaPermissionSnapshot(MediaAccess.VIDEOS_ONLY, false, true)
                else -> MediaPermissionSnapshot(MediaAccess.NONE, false, false)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val images = granted(Manifest.permission.READ_MEDIA_IMAGES)
            val videos = granted(Manifest.permission.READ_MEDIA_VIDEO)
            return when {
                images && videos -> MediaPermissionSnapshot(MediaAccess.FULL, true, true)
                images -> MediaPermissionSnapshot(MediaAccess.IMAGES_ONLY, true, false)
                videos -> MediaPermissionSnapshot(MediaAccess.VIDEOS_ONLY, false, true)
                else -> MediaPermissionSnapshot(MediaAccess.NONE, false, false)
            }
        }
        val legacy = granted(Manifest.permission.READ_EXTERNAL_STORAGE)
        return if (legacy) {
            MediaPermissionSnapshot(MediaAccess.FULL, true, true)
        } else {
            MediaPermissionSnapshot(MediaAccess.NONE, false, false)
        }
    }

    /**
     * API 34+ asks for the visual-user-selected permission together with the
     * two full types so the system can offer “选择部分照片”. A full grant
     * still wins; when the user picks a subset the OS grants only the selected
     * permission and MediaStore returns just that visible subset.
     */
    fun requestPermissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
        )
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
        )
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun requiresNotificationPrompt(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
}
