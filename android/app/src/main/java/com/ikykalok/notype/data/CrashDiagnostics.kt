package com.ikykalok.notype.data

import android.content.Context
import android.os.Build
import com.ikykalok.notype.BuildConfig
import com.ikykalok.notype.offline.WhisperCppLib
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Local-only sanitized crash capture and diagnostics summary.
 * Never transmits any data; strictly scrubs tokens, keys, and local paths.
 */
object CrashDiagnostics {
    private const val DIR_NAME = "diagnostics"
    private const val CRASH_FILE = "last_crash.txt"
    private const val MAX_BYTES = 16 * 1024

    @Volatile
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val timestamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date())
                val rawReport = buildString {
                    appendLine("Timestamp: $timestamp")
                    appendLine("Version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    appendLine("Device: Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), ${Build.SUPPORTED_ABIS.joinToString()}")
                    appendLine("Thread: ${thread.name}")
                    appendLine(sw.toString())
                }
                val file = crashFile(appContext)
                file.parentFile?.mkdirs()
                file.writeText(sanitize(rawReport).take(MAX_BYTES))
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun getLastCrash(context: Context): String? {
        val file = crashFile(context.applicationContext)
        if (!file.isFile) return null
        return runCatching { file.readText().trim().takeIf { it.isNotEmpty() } }.getOrNull()
    }

    fun clearCrashLog(context: Context) {
        runCatching { crashFile(context.applicationContext).delete() }
    }

    fun buildSummary(context: Context): String {
        val nativeStatus = runCatching {
            if (WhisperCppLib.isNativeAvailable()) "Loaded (NEON/CPU)" else "Unavailable"
        }.getOrDefault("Unavailable")
        val lastCrash = getLastCrash(context) ?: "None recorded"
        return buildString {
            appendLine("Notype ${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})")
            appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("ABIs: ${Build.SUPPORTED_ABIS.joinToString()}")
            appendLine("Offline JNI: $nativeStatus")
            appendLine("---")
            appendLine("Last Local Crash:")
            appendLine(lastCrash)
        }
    }

    fun sanitize(input: String): String {
        var text = input
        val patterns = listOf(
            Regex("""Bearer\s+[A-Za-z0-9._\-+/=]{8,}""", RegexOption.IGNORE_CASE) to "Bearer [REDACTED]",
            Regex("""(sk-|gsk_|AIza|xai-|ghp_|github_pat_)[A-Za-z0-9_\-]{8,}""") to "$1[REDACTED]",
            Regex("""([A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,})""") to "[EMAIL_REDACTED]",
            Regex("""/data/user/\d+/[^\s:]+""") to "/data/user/[UID]/[APP_DATA]"
        )
        patterns.forEach { (regex, replacement) ->
            text = regex.replace(text, replacement)
        }
        return text
    }

    private fun crashFile(context: Context): File =
        File(File(context.filesDir, DIR_NAME), CRASH_FILE)
}
