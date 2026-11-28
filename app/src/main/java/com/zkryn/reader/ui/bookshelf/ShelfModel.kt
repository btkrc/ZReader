package com.zkryn.reader.ui.bookshelf

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.*
import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zkryn.reader.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class ShelfSort(val label: String) {
    RECENT("最近阅读或导入"), TITLE("书名"), PROGRESS("阅读进度")
}

private val Context.shelfStore by preferencesDataStore("shelf")
private val sortKey = stringPreferencesKey("sort")
private val resumeOnStartupKey = booleanPreferencesKey("resume_on_startup")

class ShelfModel(app: Application) : AndroidViewModel(app) {
    private val repository = ShelfRepository(app)
    private val lock = Mutex()
    var entries by mutableStateOf(emptyList<ShelfEntry>())
        private set
    var busy by mutableStateOf(true)
        private set
    var message by mutableStateOf<String?>(null)
    internal var sort by mutableStateOf(ShelfSort.RECENT)
        private set
    internal var resumeOnStartup by mutableStateOf(false)
        private set

    init {
        viewModelScope.launch {
            try {
                app.shelfStore.data.collect { data ->
                    sort = ShelfSort.entries.firstOrNull { it.name == data[sortKey] } ?: ShelfSort.RECENT
                    resumeOnStartup = data[resumeOnStartupKey] ?: false
                }
            } catch (_: java.io.IOException) {
                message = "无法读取应用设置"
            }
        }
    }

    internal fun setResumeOnStartup(enabled: Boolean) {
        viewModelScope.launch {
            try {
                getApplication<Application>().shelfStore.edit { it[resumeOnStartupKey] = enabled }
            } catch (_: java.io.IOException) {
                message = "无法保存启动设置"
            }
        }
    }

    internal suspend fun startupBook(): Book? = withContext(Dispatchers.IO) {
        try {
            if (getApplication<Application>().shelfStore.data.first()[resumeOnStartupKey] == true) {
                repository.startupBook()
            } else null
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        }
    }

    internal fun chooseSort(value: ShelfSort) {
        viewModelScope.launch {
            try {
                getApplication<Application>().shelfStore.edit { it[sortKey] = value.name }
            } catch (_: java.io.IOException) {
                message = "无法保存书架排序"
            }
        }
    }

    fun refresh() = update { null }
    fun importFiles(uris: List<Uri>) = update { repository.importFiles(uris) }
    fun remove(book: Book) = update { repository.remove(book); "已移出书架" }
    fun rename(book: Book, title: String) = update { repository.rename(book, title); "书名已更新" }

    private fun update(operation: () -> String?) {
        viewModelScope.launch {
            lock.withLock {
                busy = true
                try {
                    val (result, latest) = withContext(Dispatchers.IO) {
                        operation() to repository.list()
                    }
                    entries = latest
                    if (result != null) message = result
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    message = "书架操作失败：" + (error.localizedMessage ?: "请重试")
                } finally {
                    busy = false
                }
            }
        }
    }

    override fun onCleared() = repository.close()
}
