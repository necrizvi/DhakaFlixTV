package com.dhakaflix.tv

import android.app.Application
import android.os.Handler
import android.os.HandlerThread
import android.widget.Toast
import coil.ImageLoader
import coil.ImageLoaderFactory
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Application with a global crash handler so that any startup failure is VISIBLE:
 * it shows a Toast with the exception and appends the full stack trace to
 * /sdcard/Android/data/com.dhakaflix.tv/files/dhakaflix_crash.txt
 *
 * Also configures the app-wide Coil image loader: zero-cache build, so no
 * bitmap RAM pool and no disk store exist at all (see newImageLoader).
 */
class FlixApp : Application(), ImageLoaderFactory {

    override fun onCreate() {
        super.onCreate()
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            writeCrashLog(thread, throwable)
            showToast(throwable)
            try { Thread.sleep(2500) } catch (_: InterruptedException) {}
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }

    /**
     * Zero-cache build: posters stream straight from the server every time.
     * No RAM bitmap pool and no disk store — nothing retained between binds,
     * so stale/mis-bucketed artwork and cache-driven memory pressure are
     * impossible by construction.
     */
    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .memoryCachePolicy(coil.request.CachePolicy.DISABLED)
            .diskCachePolicy(coil.request.CachePolicy.DISABLED)
            .crossfade(120)
            .build()

    private fun writeCrashLog(thread: Thread, throwable: Throwable) {
        try {
            val dir = getExternalFilesDir(null) ?: filesDir
            val sw = StringWriter()
            throwable.printStackTrace(PrintWriter(sw))
            File(dir, "dhakaflix_crash.txt").appendText(
                "---- ${System.currentTimeMillis()} thread=${thread.name}\n$sw\n\n"
            )
        } catch (_: Throwable) {
        }
    }

    private fun showToast(throwable: Throwable) {
        try {
            val ht = HandlerThread("crash-toast")
            ht.start()
            Handler(ht.looper).post {
                try {
                    Toast.makeText(
                        this@FlixApp,
                        "DhakaFlix error: ${throwable.javaClass.simpleName}: ${throwable.message}\n" +
                            "at ${topFrame(throwable)}",
                        Toast.LENGTH_LONG
                    ).show()
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
    }

    /** First app/library stack frame so a screenshot alone pinpoints the failure. */
    private fun topFrame(throwable: Throwable): String {
        val interesting = throwable.stackTrace.firstOrNull { st ->
            st.className.startsWith("com.dhakaflix") ||
                st.className.startsWith("okhttp3") ||
                st.className.startsWith("org.jsoup") ||
                st.className.startsWith("coil") ||
                st.className.startsWith("androidx.media3")
        }
        val f = interesting ?: throwable.stackTrace.firstOrNull() ?: return "?"
        val cls = f.className.substringAfterLast('.')
        return "$cls.${f.methodName}(${f.fileName}:${f.lineNumber})"
    }
}
