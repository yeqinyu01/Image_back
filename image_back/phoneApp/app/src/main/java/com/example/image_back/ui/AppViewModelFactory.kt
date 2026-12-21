package com.example.image_back.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.example.image_back.AppContainer
import com.example.image_back.ui.logs.LogsViewModel
import com.example.image_back.ui.media.MediaViewModel
import com.example.image_back.ui.online.OnlineLibraryViewModel
import com.example.image_back.ui.settings.SettingsViewModel
import com.example.image_back.ui.tasks.TasksViewModel

class AppViewModelFactory(private val container: AppContainer) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = when {
        modelClass.isAssignableFrom(MediaViewModel::class.java) ->
            MediaViewModel(container) as T
        modelClass.isAssignableFrom(TasksViewModel::class.java) -> TasksViewModel(container) as T
        modelClass.isAssignableFrom(LogsViewModel::class.java) -> LogsViewModel(container) as T
        modelClass.isAssignableFrom(SettingsViewModel::class.java) -> SettingsViewModel(container) as T
        modelClass.isAssignableFrom(OnlineLibraryViewModel::class.java) ->
            OnlineLibraryViewModel(container) as T
        else -> throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
