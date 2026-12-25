package io.github.hyperos.smartchg

import android.annotation.SuppressLint
import android.app.Application
import android.app.Instrumentation
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import io.github.libxposed.api.XposedModule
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
 * @param released Whether the user has lifted the limit for the current charge. Passed on like
 * [alwaysOpen]. Not persisted: the host sends its command again whenever the process starts.
 */
class ChargeLimitHooker(
    private val module: XposedModule,
    val classLoader: ClassLoader,
    val alwaysOpen: AtomicBoolean,
    val released: AtomicBoolean,
) {

    private companion object {
        // 80% of the common protect, see SmartCharge.
        const val STOCK_OPEN = "0x500011"
        const val STOCK_CLOSE = "0x10"

        const val NOTIFICATION_TEXT = "pc_health_charge_protect_noti_summary_title"

        const val ACTION_RELEASE = "io.github.hyperos.smartchg.RELEASE"

        /** Chargers may cut the power briefly to renegotiate, which does not end the charge. */
        const val RECONNECT_MILLIS = 3_000L
    }

    /** Unregisters the observer and the receiver. Null until the application has started. */
    @Volatile
    private var stopObserving: (() -> Unit)? = null

    /** Unregisters the receiver of [watchCharge]. Null unless [released]. Guarded by [alwaysOpen]. */
    private var unregisterCharge: (() -> Unit)? = null

    fun hook() {
        hookSetMiChargePath()
        onApplicationReady { app -> hookApplication(app) }
    }

    /** Takes over from the previous version, in a process whose application has already started. */
    fun hookReloaded() {
        hookSetMiChargePath()
        val observer = hookApplication(SmartCharge.currentApplication!!)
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
        if (textId != 0) hookNotification(app, textId)
        val observer = observeLimit(app, textId)
        val stopReceiving = receiveRelease(app, textId)
        stopObserving = {
            app.contentResolver.unregisterContentObserver(observer)
            stopReceiving()
        }
        return observer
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
        module.hook(SmartCharge.setMiChargePath).setId(HOOK_ID).intercept { chain ->
            if (chain.getArg(0) != SmartCharge.PATH) return@intercept chain.proceed()
            when (chain.getArg(1)) {
                STOCK_OPEN -> synchronized(alwaysOpen) {
                    val resolver = SmartCharge.currentApplication?.contentResolver
                    // The mode 1 protections send the same command and keep the stock limit.
                    alwaysOpen.set(resolver != null && ChargeLimit.isAlwaysMode(resolver))
                    if (resolver == null || !alwaysOpen.get()) return@synchronized chain.proceed()
                    if (released.get()) return@synchronized chain.proceed(arrayOf<Any>(SmartCharge.PATH, STOCK_CLOSE))
                    SmartCharge.proceedWithLimit(module, chain, resolver)
                }
                STOCK_CLOSE -> synchronized(alwaysOpen) {
                    alwaysOpen.set(false)
                    released.set(false)
                    stopWatching()
                    chain.proceed()
                }
                else -> chain.proceed()
            }
        }
    }

    /** Sends the command for the current limit and [released]. Call with the [alwaysOpen] lock held. */
    private fun reapply(): Boolean {
        val setMiChargePath = SmartCharge.setMiChargePath
        val miCharge = setMiChargePath.declaringClass.getMethod("getInstance").invoke(null)
        // Passes through the hook above, which fills in the actual command.
        return setMiChargePath.invoke(miCharge, SmartCharge.PATH, STOCK_OPEN) as Boolean
    }

    private fun observeLimit(app: Application, notificationTextId: Int): ContentObserver {
        // Without a handler, onChange runs on a binder thread, not the main thread:
        // setMiChargePath waits up to 2 seconds for the HAL.
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                synchronized(alwaysOpen) {
                    if (!alwaysOpen.get()) return
                    reapply()
                }
                if (notificationTextId != 0) refreshNotification(app, notificationTextId)
            }
        }
        app.contentResolver.registerContentObserver(ChargeLimit.uri, false, observer)
        return observer
    }

    /** Handles the notification's button. Returns how to stop. */
    private fun receiveRelease(app: Application, notificationTextId: Int): () -> Unit {
        // Not the main thread, for the same reason as in observeLimit.
        val thread = HandlerThread(LOG_TAG).apply { start() }
        val handler = Handler(thread.looper)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = release(app, notificationTextId, handler)
        }
        app.registerReceiver(receiver, IntentFilter(ACTION_RELEASE), null, handler, Context.RECEIVER_NOT_EXPORTED)
        synchronized(alwaysOpen) {
            // Released in the previous version.
            if (released.get()) watchCharge(app, notificationTextId, handler)
        }
        return {
            app.unregisterReceiver(receiver)
            synchronized(alwaysOpen) { stopWatching() }
            thread.quitSafely()
        }
    }

    private fun release(app: Application, notificationTextId: Int, handler: Handler) {
        synchronized(alwaysOpen) {
            if (!alwaysOpen.get()) return
            released.set(true)
            val applied = reapply()
            if (applied) watchCharge(app, notificationTextId, handler) else released.set(false)
            module.log(Log.INFO, LOG_TAG, "Release limit, result: $applied")
        }
        refreshNotification(app, notificationTextId)
    }

    /** Restores the limit when the released charge ends. Call with the [alwaysOpen] lock held. */
    private fun watchCharge(app: Application, notificationTextId: Int, handler: Handler) {
        val receiver = object : BroadcastReceiver() {
            /** 0 while plugged in. */
            private var unpluggedAt = 0L

            override fun onReceive(context: Context, intent: Intent) {
                val now = SystemClock.elapsedRealtime()
                if (intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) == 0) {
                    if (unpluggedAt == 0L) unpluggedAt = now
                    return
                }
                val isNewCharge = unpluggedAt != 0L && now - unpluggedAt >= RECONNECT_MILLIS
                unpluggedAt = 0L
                if (isNewCharge) {
                    if (restore("new charge")) refreshNotification(app, notificationTextId)
                } else if (intent.getIntExtra(BatteryManager.EXTRA_STATUS, 0) == BatteryManager.BATTERY_STATUS_FULL) {
                    if (restore("fully charged")) {
                        app.getSystemService(NotificationManager::class.java).cancel(notificationTextId)
                    }
                }
            }
        }
        stopWatching()
        // Sticky: also delivers the current state right away.
        app.registerReceiver(
            receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), null, handler, Context.RECEIVER_NOT_EXPORTED
        )
        unregisterCharge = { app.unregisterReceiver(receiver) }
    }

    /** Call with the [alwaysOpen] lock held. */
    private fun stopWatching() {
        unregisterCharge?.invoke()
        unregisterCharge = null
    }

    /** Returns false if the host has closed the protection in the meantime, which also ends the release. */
    private fun restore(reason: String): Boolean = synchronized(alwaysOpen) {
        if (!released.getAndSet(false)) return false
        stopWatching()
        module.log(Log.INFO, LOG_TAG, "Restore limit: $reason")
        reapply()
        true
    }

    @SuppressLint("DiscouragedApi")
    private fun findNotificationText(app: Application) =
        app.resources.getIdentifier(NOTIFICATION_TEXT, "string", app.packageName).also {
            if (it == 0) {
                module.log(Log.WARN, LOG_TAG, "$NOTIFICATION_TEXT not found, the notification keeps showing 80% and has no button")
            }
        }

    /** The host uses the text's resource ID as the notification ID. */
    private fun hookNotification(app: Application, textId: Int) {
        val notify = NotificationManager::class.java
            .getDeclaredMethod("notify", Int::class.javaPrimitiveType, Notification::class.java)
        module.hook(notify).setId(HOOK_ID).intercept { chain ->
            if (chain.getArg(0) != textId) return@intercept chain.proceed()
            chain.proceed(arrayOf<Any>(textId, customize(app, textId, chain.getArg(1) as Notification)))
        }
    }

    /**
     * Posts the notification again if it is showing. Runs in the host's process, so the host's
     * notification permission applies.
     */
    @SuppressLint("NotificationPermission")
    private fun refreshNotification(app: Application, textId: Int) {
        val manager = app.getSystemService(NotificationManager::class.java)
        val posted = manager.activeNotifications.firstOrNull { it.id == textId } ?: return
        manager.notify(posted.tag, posted.id, customize(app, textId, posted.notification))
    }

    /** Shows the user's limit and the button, or that the limit is lifted. */
    private fun customize(app: Application, textId: Int, notification: Notification): Notification {
        val resources = module.resourcesFor(app)
        val builder = Notification.Builder.recoverBuilder(app, notification).setOnlyAlertOnce(true)
        if (released.get()) {
            // The builder keeps the recovered actions when it is given none.
            return builder.setContentText(resources.getString(R.string.released)).build().apply { actions = null }
        }
        val intent = Intent(ACTION_RELEASE).setPackage(app.packageName)
        val release = PendingIntent.getBroadcast(app, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        return builder
            .setContentText(app.getString(textId, ChargeLimit.format(ChargeLimit.get(app.contentResolver))))
            .setActions(Notification.Action.Builder(null, resources.getString(R.string.release), release).build())
            // The host sets this on its own notifications with a button.
            .addExtras(Bundle().apply { putBoolean("miui.showAction", true) })
            .build()
    }
}
