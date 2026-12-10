package com.example.mymrapp

import com.example.mymrapp.content.HomeStage
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.dsl.DefaultStage
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope

fun mainApp(scope: SpatialAppScope) =
    with(scope) {
        android.util.Log.d("MRBALL", "mainApp invoked")
        DefaultStage {
            PicoTheme {
                HomeStage()
            }
        }
    }

