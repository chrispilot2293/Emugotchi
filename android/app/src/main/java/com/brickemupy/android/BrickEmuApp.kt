package com.brickemupy.android

import android.app.Application

class BrickEmuApp : Application() {
    override fun onCreate() {
        super.onCreate()
        com.brickemupy.android.wearsync.NetworkMirrorServer.start(this)
    }
}
