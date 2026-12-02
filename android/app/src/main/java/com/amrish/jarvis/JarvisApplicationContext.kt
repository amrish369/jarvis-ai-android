package com.amrish.jarvis

import android.app.Application

/** Holds an application context for browser intents; never retains an Activity. */
class JarvisApplicationContext : Application() {
    override fun onCreate() {
        super.onCreate()
        context = this
    }

    companion object {
        lateinit var context: Application
            private set
    }
}
