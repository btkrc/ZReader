package com.zkryn.reader

import android.os.Bundle
import androidx.activity.viewModels
import com.zkryn.reader.ui.bookshelf.ShelfModel
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.zkryn.reader.ui.bookshelf.BookshelfScreen
import com.zkryn.reader.ui.theme.ZReaderTheme

class MainActivity : ComponentActivity() {
    private val shelf: ShelfModel by viewModels()

    override fun onResume() {
        super.onResume()
        shelf.refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ZReaderTheme { BookshelfScreen(shelf) }
        }
    }
}
