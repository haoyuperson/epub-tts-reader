package com.tingshu.reader

import android.app.Application
import com.tingshu.reader.data.AppDatabase
import com.tingshu.reader.data.BookRepository
import com.tingshu.reader.data.SettingsRepository
import com.tingshu.reader.playback.PlaybackStatusHolder

class TingshuApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}

/** Manual dependency container shared by activities and the playback service. */
class AppContainer(app: Application) {
    val database: AppDatabase = AppDatabase.create(app)
    val books: BookRepository = BookRepository(app, database.bookDao())
    val settings: SettingsRepository = SettingsRepository(app, defaultModelId = "")
    val playbackStatus: PlaybackStatusHolder = PlaybackStatusHolder()
}

val android.content.Context.appContainer: AppContainer
    get() = (applicationContext as TingshuApp).container
