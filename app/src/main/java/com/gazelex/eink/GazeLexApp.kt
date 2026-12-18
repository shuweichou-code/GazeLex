package com.gazelex.eink

import android.app.Application
import com.gazelex.eink.data.AppDatabase
import com.gazelex.eink.data.Prefs
import com.gazelex.eink.tts.TtsManager

class GazeLexApp : Application() {
    lateinit var prefs: Prefs
        private set
    lateinit var db: AppDatabase
        private set
    lateinit var tts: TtsManager
        private set

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        db = AppDatabase(this)
        tts = TtsManager(this, prefs)
    }

    override fun onTerminate() {
        super.onTerminate()
        tts.shutdown()
    }
}
