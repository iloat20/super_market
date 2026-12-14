package app.supermarket

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import java.io.File

/**
 * 应用装配入口（Hilt）。
 *
 * W20 起还负责**崩溃取证**：dev 通道把未捕获异常的堆栈落到
 * `filesDir/last-crash.txt`，下次启动由 [MainActivity] 弹出来 ——
 * 手机是云控设备，`adb logcat` 拿不到，闪退只能靠这条闭环定位。
 * 正式包不弹（提示逻辑里按 applicationId 判定），只写文件。
 */
@HiltAndroidApp
class SupermarketApp : Application() {

    override fun onCreate() {
        super.onCreate()
        installCrashLogger()
    }

    private fun installCrashLogger() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // 崩溃取证本身绝不能再抛（否则会盖掉原始堆栈）
            try {
                File(filesDir, CRASH_FILE).writeText(
                    buildString {
                        appendLine("${error.javaClass.name}: ${error.message}")
                        appendLine(error.stackTraceToString())
                    },
                )
            } catch (_: Throwable) {
                // 取证失败就放弃，原异常继续走系统处理
            }
            previous?.uncaughtException(thread, error)
        }
    }

    companion object {
        /** 上一次未捕获异常的堆栈（单文件覆盖写）。 */
        const val CRASH_FILE: String = "last-crash.txt"
    }
}
