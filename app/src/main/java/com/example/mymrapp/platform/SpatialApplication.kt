package com.example.mymrapp.platform

import android.app.Application
import com.pico.spatial.ui.foundation.dsl.launch
import com.example.mymrapp.mainApp

class SpatialApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        android.util.Log.d("MRBALL", "application onCreate, launching mainApp")
        launch(::mainApp)
    }
}
