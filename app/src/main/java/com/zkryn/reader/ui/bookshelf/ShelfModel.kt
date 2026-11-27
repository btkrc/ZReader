package com.zkryn.reader.ui.bookshelf

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zkryn.reader.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class ShelfModel(app: Application) : AndroidViewModel(app) {
    private val repository = ShelfRepository(app)
    private val lock = Mutex()
    var entries by mutableStateOf(emptyList<ShelfEntry>())
        private set
    var busy by mutableStateOf(true)
        private set
    var message by mutableStateOf<String?>(null)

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
