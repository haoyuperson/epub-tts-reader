package com.tingshu.reader

import android.app.Application
import com.tingshu.reader.data.AppDatabase
import com.tingshu.reader.data.BookRepository
import com.tingshu.reader.data.SettingsRepository
import com.tingshu.reader.playback.PlaybackStatusHolder
import com.tingshu.reader.tts.ModelCatalog
import com.tingshu.reader.tts.ModelManager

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
    val models: ModelManager = ModelManager(app)
    val settings: SettingsRepository = SettingsRepository(app, defaultModelId = ModelCatalog.DEFAULT.id)
    val playbackStatus: PlaybackStatusHolder = PlaybackStatusHolder()
}

val android.content.Context.appContainer: AppContainer
    get() = (applicationContext as TingshuApp).container
