package com.aihub.manager

import android.app.Application
import com.aihub.manager.cloud.KeyStoreVault

class ModelManagerApp : Application() {

    val vault by lazy { KeyStoreVault(this) }

    override fun onCreate() {
        super.onCreate()
    }
}
