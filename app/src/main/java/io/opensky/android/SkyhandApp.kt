package io.opensky.android

import android.app.Application
import android.content.Context
import io.opensky.android.core.DiagnosticsLog
import io.opensky.android.core.OpenSkyEngine

/**
 * Manual zero-overhead application dependency container & local crash diagnostics hook.
 */
class AppContainer(context: Context) {
    val engine: OpenSkyEngine = OpenSkyEngine.getInstance(context.applicationContext)
}

class SkyhandApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        installLocalCrashLogger()
    }

    private fun installLocalCrashLogger() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            DiagnosticsLog.record("CRASH", "${throwable.javaClass.simpleName}: ${throwable.message ?: "fatal"}")
            previous?.uncaughtException(thread, throwable)
        }
    }

    companion object {
        fun container(context: Context): AppContainer {
            val app = context.applicationContext
            return if (app is SkyhandApp) app.container else AppContainer(app)
        }
    }
}
