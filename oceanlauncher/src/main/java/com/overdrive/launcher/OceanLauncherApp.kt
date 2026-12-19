package com.overdrive.launcher

import android.app.Application
import com.overdrive.rails.RailsClient

class OceanLauncherApp : Application() {
    lateinit var rails: RailsClient
        private set
    lateinit var systemBar: SystemBarController
        private set

    private val railOwners = HashSet<String>()

    override fun onCreate() {
        super.onCreate()
        MediaNowService.AppContextHolder.context = applicationContext
        rails = RailsClient(this)
        systemBar = SystemBarController(this, rails)
    }

    /** Connects the shared rails client only while at least one owner needs it. Main thread. */
    fun acquireRails(owner: String) {
        val wasEmpty = railOwners.isEmpty()
        if (!railOwners.add(owner)) return
        if (wasEmpty) rails.connect()
    }

    /** Releases one owner; disconnects rails when the last owner is gone. Main thread. */
    fun releaseRails(owner: String) {
        if (!railOwners.remove(owner)) return
        if (railOwners.isEmpty()) rails.disconnect()
    }
}
