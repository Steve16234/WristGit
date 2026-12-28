package dev.wristgit

import android.app.Application

class WristGitApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Texts.init(this)
        LegacyTls.install(this)
    }
}
