package com.primeott.app

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.primeott.app.data.remote.SessionManager
import com.primeott.app.presentation.common.LocaleHelper
import com.primeott.app.presentation.common.ReyzoNotificationCenter
import com.primeott.app.presentation.friends.FriendsManager
import java.util.Locale

class PrimeOttApp : Application() {
    private var startedActivityCount = 0

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(LocaleHelper.applyLocale(base))
    }

    override fun onCreate() {
        super.onCreate()
        val lang = SessionManager.getLanguage(this)
        Locale.setDefault(Locale(lang))
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(lang))
        com.primeott.app.data.local.SmartCacheManager.init(this)
        com.primeott.app.data.repository.OttRepository.hydrateFromSmartCache(lang)
        ReyzoNotificationCenter.ensureChannels(this)
        ReyzoNotificationCenter.schedulePeriodicWorker(this)

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {
                val wasBackground = startedActivityCount == 0
                startedActivityCount++
                if (wasBackground) {
                    ReyzoNotificationCenter.onAppForegrounded(this@PrimeOttApp)
                }
            }
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {
                startedActivityCount = (startedActivityCount - 1).coerceAtLeast(0)
                if (startedActivityCount == 0 && !activity.isChangingConfigurations) {
                    FriendsManager.sendOfflineAsync(this@PrimeOttApp)
                    ReyzoNotificationCenter.onAppBackgrounded(this@PrimeOttApp)
                }
            }
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }
}
