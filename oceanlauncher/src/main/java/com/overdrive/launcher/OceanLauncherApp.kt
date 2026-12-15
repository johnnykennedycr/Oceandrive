package com.overdrive.launcher

import android.app.Application
import com.overdrive.rails.RailsClient

class OceanLauncherApp : Application() {
    lateinit var rails: RailsClient
        private set

    override fun onCreate() {
        super.onCreate()
        rails = RailsClient(this)
    }
}
