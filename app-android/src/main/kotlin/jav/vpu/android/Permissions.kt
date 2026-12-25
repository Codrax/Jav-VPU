package jav.vpu.android

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build

object Permissions {
    const val REQUEST_CODE = 78

    /** Notifications are optional (the service runs without them); asks once, then starts the service. */
    fun startService(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 33 &&
            activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_CODE)
        }
        VpuService.start(activity)
    }
}
