package com.example.mymrapp.platform

import android.os.Bundle
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity

class LaunchActivity : SpatialLaunchActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestRuntimePermissions()
    }

    private fun requestRuntimePermissions() {
        val wanted = PERMISSIONS.filter { perm ->
            ContextCompat.checkSelfPermission(this, perm) != PackageManager.PERMISSION_GRANTED
        }
        Log.i(TAG, "missing permissions: ${wanted.joinToString().ifEmpty { "none" }}")
        if (wanted.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, wanted.toTypedArray(), REQUEST_CODE)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE) {
            val granted = permissions.filterIndexed { i, _ ->
                grantResults.getOrNull(i) == PackageManager.PERMISSION_GRANTED
            }
            val denied = permissions.filterNot { it in granted }
            Log.i(TAG, "granted=${granted.joinToString().ifEmpty { "none" }} denied=${denied.joinToString().ifEmpty { "none" }}")
        }
    }

    private companion object {
        const val TAG = "MAGICBALL"
        const val REQUEST_CODE = 0x501
        val PERMISSIONS = arrayOf(
            "com.picovr.permission.HAND_TRACKING",
            "com.picovr.permission.SPATIAL_DATA",
        )
    }
}
