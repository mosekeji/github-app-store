package com.xingbang.app

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 极简崩溃记录：未捕获异常时把版本、机型和堆栈写到
 * Android/data/com.xingbang.app/files/crash/crash-时间.txt，便于判断是机型问题还是源码问题。
 * 写日志失败不影响系统默认崩溃处理。
 */
object CrashLog {
    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val dir = File(app.getExternalFilesDir(null) ?: app.filesDir, "crash")
                dir.mkdirs()
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                File(dir, "crash-$stamp.txt").writeText(
                    buildString {
                        appendLine("app: GitHub 星榜 ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                        appendLine("device: ${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                        appendLine("time: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}")
                        appendLine()
                        appendLine(Log.getStackTraceString(error))
                    }
                )
            }
            previous?.uncaughtException(thread, error)
        }
    }
}
