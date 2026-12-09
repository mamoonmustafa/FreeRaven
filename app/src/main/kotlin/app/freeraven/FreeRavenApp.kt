package app.freeraven

import app.freeraven.core.data.log.AppLog
import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@HiltAndroidApp
class FreeRavenApp : Application(), Configuration.Provider {
    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject lateinit var runNotifier: app.freeraven.stop.RunNotifier
    @Inject lateinit var modelLifecycle: app.freeraven.orchestrator.ModelLifecycle
    @Inject lateinit var galleryPrefs: app.freeraven.gallery.GalleryPrefs
    @Inject lateinit var galleryScheduler: app.freeraven.gallery.GalleryScheduler
    @Inject lateinit var shizuku: app.freeraven.shell.ShizukuManager
    @Inject lateinit var crashReports: app.freeraven.crash.CrashReports
    @Inject lateinit var routines: app.freeraven.routines.RoutineScheduler

    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()
        AppLog.session("FreeRaven $version · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE}")
        // First: catch and record crashes, and collect the report of a previous one.
        crashReports.install()
        runNotifier.start()
        shizuku.start()
        // Photo search: make sure new photos keep being indexed (content triggers fire once).
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default + kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
            app.freeraven.core.data.log.AppLog.e("startup", "Background error", e)
        }).launch {
            if (galleryPrefs.enabled.first()) galleryScheduler.watchNewPhotos()
            // Routines: make sure each one's next run is scheduled (after an update, for example).
            routines.scheduleAll()
        }
        // Minimized / back again. Minimizing keeps the model loaded unless the user set a timer.
        androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onStart(owner: androidx.lifecycle.LifecycleOwner) {
                runNotifier.setAppVisible(true)
                modelLifecycle.appForegrounded()
            }
            override fun onStop(owner: androidx.lifecycle.LifecycleOwner) {
                runNotifier.setAppVisible(false)
                modelLifecycle.appBackgrounded()
            }
        })
    }

    /** Android is short of memory while we are in the background: give the model's RAM back. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        @Suppress("DEPRECATION")
        // Android 14+ sends BACKGROUND on every minimize; only COMPLETE means memory is really short.
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE) modelLifecycle.lowMemory()
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()
}
