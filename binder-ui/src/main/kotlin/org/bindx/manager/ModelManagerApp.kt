package org.bindx.manager

import android.app.Application
import org.bindx.manager.cloud.KeyStoreVault

class ModelManagerApp : Application() {

    val vault by lazy { KeyStoreVault(this) }

    override fun onCreate() {
        super.onCreate()
    }
}
