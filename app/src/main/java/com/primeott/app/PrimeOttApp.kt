package com.primeott.app

import android.app.Application
import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.primeott.app.data.remote.SessionManager
import com.primeott.app.presentation.common.LocaleHelper
import java.util.Locale

class PrimeOttApp : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(LocaleHelper.applyLocale(base))
    }

    override fun onCreate() {
        super.onCreate()
        val lang = SessionManager.getLanguage(this)
        Locale.setDefault(Locale(lang))
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(lang))
        com.primeott.app.presentation.common.ReyzoNotificationCenter.ensureChannels(this)
        com.primeott.app.presentation.common.ReyzoNotificationCenter.schedulePeriodicWorker(this)
    }
}
