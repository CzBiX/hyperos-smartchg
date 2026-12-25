package io.github.hyperos.smartchg

import android.annotation.SuppressLint
import android.app.Application
import android.content.ContentResolver
import android.util.Log
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method

/** The framework's interface to the charging driver, used by both Security Center and system_server. */
object SmartCharge {

    const val PATH = "smart_chg"

    // (percent << 16) | common protect (0x10) | on (0x1)
    private const val COMMON_PROTECT_ON = 0x11

    // Not initialized here: this runs before system_server has started its services.
    val setMiChargePath: Method = Class.forName("miui.util.IMiCharge", false, SmartCharge::class.java.classLoader)
        .getDeclaredMethod("setMiChargePath", String::class.java, String::class.java)

    @SuppressLint("PrivateApi")
    private val currentApplicationMethod: Method =
        Class.forName("android.app.ActivityThread").getMethod("currentApplication")

    /** Null until the process has created its application. system_server has one too. */
    val currentApplication: Application?
        get() = currentApplicationMethod.invoke(null) as Application?

    /** Continues a call of [setMiChargePath] with the user's limit instead of the stock one. */
    fun proceedWithLimit(module: XposedModule, chain: Chain, resolver: ContentResolver): Any? {
        val limit = ChargeLimit.get(resolver)
        val command = "0x" + ((limit shl 16) or COMMON_PROTECT_ON).toString(16)
        return chain.proceed(arrayOf<Any>(PATH, command)).also {
            module.log(Log.INFO, LOG_TAG, "Apply limit $limit%: $command, result: $it")
        }
    }
}
