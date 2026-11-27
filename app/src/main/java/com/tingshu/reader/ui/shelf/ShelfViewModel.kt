package com.tingshu.reader.ui.shelf

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tingshu.reader.R
import com.tingshu.reader.appContainer
import com.tingshu.reader.data.BookEntity
import com.tingshu.reader.data.BookWithProgress
import com.tingshu.reader.data.ImportResult
import com.tingshu.reader.epub.EpubParseException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ShelfViewModel(app: Application) : AndroidViewModel(app) {
    private val books = app.appContainer.books

    val shelf: StateFlow<List<BookWithProgress>?> = books.observeShelf()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _importing = MutableStateFlow(false)
    val importing: StateFlow<Boolean> = _importing.asStateFlow()

    sealed interface Event {
        data class Message(val text: String) : Event
        data class OpenBook(val bookId: Long) : Event
    }

    private val _events = Channel<Event>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    fun import(uri: Uri, openAfterImport: Boolean) {
        viewModelScope.launch {
            _importing.value = true
            val context = getApplication<Application>()
            try {
                when (val result = books.import(uri)) {
                    is ImportResult.Imported -> {
                        _events.send(Event.Message(context.getString(R.string.import_success)))
                        if (openAfterImport) _events.send(Event.OpenBook(result.bookId))
                    }
                    is ImportResult.AlreadyExists -> {
                        _events.send(Event.Message(context.getString(R.string.import_duplicate)))
                        if (openAfterImport) _events.send(Event.OpenBook(result.bookId))
                    }
                }
            } catch (e: EpubParseException) {
                _events.send(Event.Message(context.getString(R.string.import_failed_invalid, e.message ?: "")))
            } catch (e: Exception) {
                _events.send(Event.Message(context.getString(R.string.import_failed_io, e.message ?: e.javaClass.simpleName)))
            } finally {
                _importing.value = false
            }
        }
    }

    fun delete(book: BookEntity) {
        viewModelScope.launch { books.delete(book) }
    }
}
