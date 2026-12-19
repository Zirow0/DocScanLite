package com.docscanlite

import android.app.Application
import com.docscanlite.di.androidPlatformModule
import com.docscanlite.di.sharedAppModule
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import timber.log.Timber

/**
 * Application class for DocScan Lite on Android
 * Initializes Koin Multiplatform DI and Timber logging
 */
class DocScanApp : Application() {

    override fun onCreate() {
        super.onCreate()

        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }

        startKoin {
            androidContext(this@DocScanApp)
            modules(
                androidPlatformModule(this@DocScanApp),
                sharedAppModule
            )
        }

        Timber.d("DocScan Lite Android app initialized")
    }
}
