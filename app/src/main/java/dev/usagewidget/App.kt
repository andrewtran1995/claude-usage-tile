package dev.usagewidget

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifier.createChannel(this)
        UnlockWatcher.apply(this)
    }
}
