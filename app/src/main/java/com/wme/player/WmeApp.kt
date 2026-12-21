package com.wme.player

import android.app.Application

/** Applies the saved light / dark theme before any screen opens. */
class WmeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppSettings.applyTheme(this)
    }
}
