package dev.stade.beemio

import android.app.Application
import android.content.Context

private var appContext: Context? = null

fun requireAppContext(): Context = checkNotNull(appContext) { "application not started" }

class BeemioApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        appContext = applicationContext
    }
}
