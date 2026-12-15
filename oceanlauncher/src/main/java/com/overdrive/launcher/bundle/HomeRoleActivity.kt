package com.overdrive.launcher.bundle

import android.app.Activity
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings

/**
 * Asks Android for the HOME role on the launcher's own behalf (BundleContract.LAUNCHER_HOME_ROLE_ACTIVITY).
 * RESULT_OK means this app holds the role.
 */
class HomeRoleActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = getSystemService(Context.ROLE_SERVICE) as RoleManager
            if (rm.isRoleAvailable(RoleManager.ROLE_HOME) && !rm.isRoleHeld(RoleManager.ROLE_HOME)) {
                startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_HOME), REQ_ROLE)
            } else {
                finishWith(rm.isRoleHeld(RoleManager.ROLE_HOME))
            }
        } else {
            startActivityForResult(Intent(Settings.ACTION_HOME_SETTINGS), REQ_SETTINGS)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = getSystemService(Context.ROLE_SERVICE) as RoleManager
            finishWith(rm.isRoleHeld(RoleManager.ROLE_HOME))
        } else {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val homePkg = packageManager.resolveActivity(intent, 0)?.activityInfo?.packageName
            finishWith(homePkg == packageName)
        }
    }

    private fun finishWith(ok: Boolean) {
        setResult(if (ok) RESULT_OK else RESULT_CANCELED)
        finish()
    }

    companion object {
        private const val REQ_ROLE = 4201
        private const val REQ_SETTINGS = 4202
    }
}
