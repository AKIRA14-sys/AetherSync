package com.aethersync.app

import android.app.Application
import com.aethersync.app.session.SessionManager

class SwipeDropApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        SessionManager.init(this)
    }
}
