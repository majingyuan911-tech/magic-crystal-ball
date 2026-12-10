package com.example.mymrapp.platform

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity

class LaunchActivity : SpatialLaunchActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        android.util.Log.d("MRBALL", "LaunchActivity onCreate")
        requestHandTracking()
    }

    private fun requestHandTracking() {
        val granted = ContextCompat.checkSelfPermission(
            this,
            "com.picovr.permission.HAND_TRACKING",
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf("com.picovr.permission.HAND_TRACKING"),
                REQUEST_HAND_TRACKING,
            )
        }
    }

    private companion object {
        const val REQUEST_HAND_TRACKING = 0x501
    }
}
