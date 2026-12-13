package com.esp32android.toolkit

import android.app.Application
import com.esp32android.toolkit.di.AppContainer

class Esp32Application : Application() {
    val container: AppContainer by lazy { AppContainer(this) }

    override fun onTerminate() {
        container.dispose()
        super.onTerminate()
    }
}
