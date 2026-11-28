package com.zkryn.reader

import android.os.Bundle
import android.content.Intent
import androidx.activity.viewModels
import com.zkryn.reader.ui.bookshelf.ShelfModel
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import com.zkryn.reader.ui.bookshelf.BookshelfScreen
import com.zkryn.reader.ui.reader.ReaderActivity
import com.zkryn.reader.ui.theme.ZReaderTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val shelf: ShelfModel by viewModels()
    private var checkingStartup by mutableStateOf(false)

    override fun onResume() {
        super.onResume()
        if (!checkingStartup) shelf.refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        checkingStartup = !startupChecked && savedInstanceState == null && isTaskRoot
        startupChecked = true
        setContent {
            ZReaderTheme {
                if (checkingStartup) Surface(Modifier.fillMaxSize()) {} else BookshelfScreen(shelf)
            }
        }
        if (checkingStartup) lifecycleScope.launch {
            val book = shelf.startupBook()
            lifecycle.withResumed {
                checkingStartup = false
                if (book == null) shelf.refresh() else startActivity(
                    Intent(this@MainActivity, ReaderActivity::class.java)
                        .putExtra("bookUri", book.uri)
                        .putExtra(ReaderActivity.AUTO_RESUME_EXTRA, true)
                )
            }
        }
    }

    private companion object {
        var startupChecked = false
    }
}
