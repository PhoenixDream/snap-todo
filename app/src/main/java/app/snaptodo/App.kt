package app.snaptodo

import android.app.Application
import android.content.Context

class App : Application() {
    val repo by lazy { Repo(this) }

    override fun onCreate() {
        super.onCreate()
        Reminders.createChannel(this)
    }
}

val Context.repo get() = (applicationContext as App).repo
