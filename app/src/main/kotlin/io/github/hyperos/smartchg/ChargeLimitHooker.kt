package io.github.hyperos.smartchg

import android.annotation.SuppressLint
import android.app.Application
import android.app.Instrumentation
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.database.ContentObserver
import android.util.Log
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Rewrites the hard-coded 80% that the host sends to the charging driver.
 *
 * Hooks the framework's IMiCharge instead of the host's callers, whose names are obfuscated
 * and change between versions.
 *
 * @param alwaysOpen Whether MODE_ALWAYS currently limits charging. False while the periodic full
 * charge is allowed. Also the lock that keeps a re-apply from landing after the host has closed the
 * protection. A hot reload passes the same instance on, so calls still running in the previous
 * version stay in sync with the new one.
 */
class ChargeLimitHooker(
    private val module: XposedModule,
    val classLoader: ClassLoader,
    val alwaysOpen: AtomicBoolean,
) {

    private companion object {
        const val PATH_SMART_CHG = "smart_chg"

        // (percent << 16) | common protect (0x10) | on (0x1)
        const val COMMON_PROTECT_ON = 0x11
        const val STOCK_OPEN = "0x500011"
        const val STOCK_CLOSE = "0x10"

        const val NOTIFICATION_TEXT = "pc_health_charge_protect_noti_summary_title"
    }

    /** Unregisters the limit observer. Null until the application has started. */
    @Volatile
    private var stopObserving: (() -> Unit)? = null

    private val setMiChargePath: Method = Class.forName("miui.util.IMiCharge", false, classLoader)
        .getDeclaredMethod("setMiChargePath", String::class.java, String::class.java)

    @SuppressLint("PrivateApi")
    private val currentApplication: Method =
        Class.forName("android.app.ActivityThread").getMethod("currentApplication")

    fun hook() {
        hookSetMiChargePath()
        onApplicationReady { app -> hookApplication(app) }
    }

    /** Takes over from the previous version, in a process whose application has already started. */
    fun hookReloaded() {
        hookSetMiChargePath()
        val observer = hookApplication(currentApplication.invoke(null) as Application)
        // Catches up on a change made while neither version was observing.
        observer.onChange(false)
    }

    /** Prepares for being replaced. Returns false while the application is still starting. */
    fun stop(): Boolean {
        val stop = stopObserving ?: return false
        stop()
        return true
    }

    private fun hookApplication(app: Application): ContentObserver {
        val textId = findNotificationText(app)
        if (textId != 0) hookNotificationText(app, textId)
        return observeLimit(app, textId)
    }

    private fun onApplicationReady(action: (Application) -> Unit) {
        val onCreate = Instrumentation::class.java
            .getDeclaredMethod("callApplicationOnCreate", Application::class.java)
        module.hook(onCreate).setId(HOOK_ID).intercept { chain ->
            val result = chain.proceed()
            // The process may also create applications of other packages.
            val app = chain.getArg(0) as Application
            if (app.packageName == SECURITY_CENTER) action(app)
            result
        }
    }

    private fun hookSetMiChargePath() {
        module.hook(setMiChargePath).setId(HOOK_ID).intercept { chain ->
            if (chain.getArg(0) != PATH_SMART_CHG) return@intercept chain.proceed()
            when (chain.getArg(1)) {
                STOCK_OPEN -> synchronized(alwaysOpen) {
                    val resolver = (currentApplication.invoke(null) as Application?)?.contentResolver
                    // The mode 1 protections send the same command and keep the stock limit.
                    alwaysOpen.set(resolver != null && ChargeLimit.isAlwaysMode(resolver))
                    if (resolver == null || !alwaysOpen.get()) return@synchronized chain.proceed()
                    val limit = ChargeLimit.get(resolver)
                    val command = "0x" + ((limit shl 16) or COMMON_PROTECT_ON).toString(16)
                    chain.proceed(arrayOf<Any>(PATH_SMART_CHG, command)).also {
                        module.log(Log.INFO, LOG_TAG, "Apply limit $limit%: $command, result: $it")
                    }
                }
                STOCK_CLOSE -> synchronized(alwaysOpen) {
                    alwaysOpen.set(false)
                    chain.proceed()
                }
                else -> chain.proceed()
            }
        }
    }

    private fun observeLimit(app: Application, notificationTextId: Int): ContentObserver {
        // Without a handler, onChange runs on a binder thread, not the main thread:
        // setMiChargePath waits up to 2 seconds for the HAL.
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                synchronized(alwaysOpen) {
                    if (!alwaysOpen.get()) return
                    val miCharge = setMiChargePath.declaringClass.getMethod("getInstance").invoke(null)
                    // Passes through the hook above, which fills in the new limit.
                    setMiChargePath.invoke(miCharge, PATH_SMART_CHG, STOCK_OPEN)
                }
                if (notificationTextId != 0) refreshNotification(app, notificationTextId)
            }
        }
        app.contentResolver.registerContentObserver(ChargeLimit.uri, false, observer)
        stopObserving = { app.contentResolver.unregisterContentObserver(observer) }
        return observer
    }

    @SuppressLint("DiscouragedApi")
    private fun findNotificationText(app: Application) =
        app.resources.getIdentifier(NOTIFICATION_TEXT, "string", app.packageName).also {
            if (it == 0) {
                module.log(Log.WARN, LOG_TAG, "$NOTIFICATION_TEXT not found, the notification keeps showing 80%")
            }
        }

    private fun hookNotificationText(app: Application, textId: Int) {
        val getString = Context::class.java
            .getDeclaredMethod("getString", Int::class.javaPrimitiveType, Array<Any>::class.java)
        module.hook(getString).setId(HOOK_ID).intercept { chain ->
            if (chain.getArg(0) != textId) return@intercept chain.proceed()
            val limit = ChargeLimit.format(ChargeLimit.get(app.contentResolver))
            chain.proceed(arrayOf<Any>(textId, arrayOf<Any>(limit)))
        }
    }

    /** The host uses the text's resource ID as the notification ID. */
    private fun refreshNotification(app: Application, textId: Int) {
        val manager = app.getSystemService(NotificationManager::class.java)
        val posted = manager.activeNotifications.firstOrNull { it.id == textId } ?: return
        val updated = Notification.Builder.recoverBuilder(app, posted.notification)
            .setContentText(app.getString(textId, ChargeLimit.format(ChargeLimit.STOCK)))
            .setOnlyAlertOnce(true)
            .build()
        manager.notify(posted.tag, posted.id, updated)
    }
}
