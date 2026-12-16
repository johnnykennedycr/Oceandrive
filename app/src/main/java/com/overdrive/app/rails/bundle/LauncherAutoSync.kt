package com.overdrive.app.rails.bundle

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.overdrive.rails.bundle.BundleContract
import java.util.Properties

/**
 * Nudges core's bundle extension when this app carries a newer launcher APK than the one installed.
 *
 * Core already checks at daemon start and on package events, but after an app update the daemon may be old
 * or busy, or the check can be deferred. A forced ACTION_CHECK requested from the freshly updated app closes
 * that gap so the new launcher reaches the device right after the main app update.
 */
object LauncherAutoSync {
    private const val TAG = "LauncherAutoSync"
    private const val TIMEOUT_MS = 180_000L

    private val main = Handler(Looper.getMainLooper())
    private var client: BundleClient? = null
    private var requested = false
    private var bundledCode = 0

    private val timeout = Runnable {
        finish("timeout")
    }

    /** Main thread. Safe to call repeatedly; starts one sync when the installed launcher is older. */
    fun maybeSync(context: Context) {
        val app = context.applicationContext
        val existing = client
        if (existing != null) {
            existing.refresh()
            return
        }
        val bundled = bundledVersionCode(app)
        if (bundled <= 0) return
        val installed = installedVersionCode(app)
        if (installed >= bundled) return
        val c = BundleClient(app)
        client = c
        requested = false
        bundledCode = bundled
        main.removeCallbacks(timeout)
        main.postDelayed(timeout, TIMEOUT_MS)
        Log.i(TAG, "bundled launcher $bundled is newer than installed $installed; asking core")
        c.start { report -> onReport(c, report) }
    }

    private fun onReport(c: BundleClient, report: BundleClient.Report) {
        if (client !== c) return
        if (!report.live) return
        val s = report.status
        if (!s.updateDue()) {
            finish("up to date")
            return
        }
        if (requested) return
        val phase = s.phase
        if (phase == BundleContract.PHASE_INSTALLING || phase == BundleContract.PHASE_CHECKING ||
            phase == BundleContract.PHASE_WORKING) return
        requested = true
        c.request(BundleContract.ACTION_CHECK) { code, detail, view ->
            if (client !== c) return@request
            val after = view?.status
            Log.i(TAG, "forced bundle check: result=$code detail=$detail status=$after")
            if (after != null && after.installed && after.installedVersionCode >= bundledCode.toLong()) {
                finish("launcher updated to ${after.installedVersionName ?: after.installedVersionCode}")
            } else if (code == BundleContract.RESULT_UNAVAILABLE) {
                requested = false
            } else {
                // Core schedules its own retry on transient failures; a permanent refusal is shown in Settings.
                finish("check result $code")
            }
        }
    }

    private fun finish(why: String) {
        main.removeCallbacks(timeout)
        val c = client
        client = null
        requested = false
        if (c != null) {
            Log.i(TAG, "auto sync finished: $why")
            try { c.close() } catch (_: Throwable) {}
        }
    }

    private fun bundledVersionCode(context: Context): Int = try {
        context.assets.open(BundleContract.ASSET_INFO).use { input ->
            val p = Properties()
            p.load(input)
            p.getProperty(BundleContract.INFO_VERSION_CODE)?.trim()?.toIntOrNull() ?: 0
        }
    } catch (_: Throwable) {
        0
    }

    private fun installedVersionCode(context: Context): Long = try {
        context.packageManager.getPackageInfo(BundleContract.LAUNCHER_PACKAGE, 0).longVersionCode
    } catch (_: Throwable) {
        0L
    }
}
