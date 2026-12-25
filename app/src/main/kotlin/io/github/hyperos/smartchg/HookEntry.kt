package io.github.hyperos.smartchg

import android.app.Application
import android.content.Context
import android.content.res.Resources
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam
import java.util.concurrent.atomic.AtomicBoolean

const val LOG_TAG = "SmartChgLimit"

const val SECURITY_CENTER = "com.miui.securitycenter"

/**
 * One ID is enough, because IDs are per method and each method is hooked once. Keep it between
 * releases: a hot reload replaces the hook of the previous version that has the same ID.
 */
const val HOOK_ID = "smartchg"

/** The module's own resources, in the language of the host's [context]. */
fun XposedModule.resourcesFor(context: Context): Resources = context.packageManager
    .getResourcesForApplication(moduleApplicationInfo, context.resources.configuration)

/** Listed in META-INF/xposed/java_init.list. */
class HookEntry : XposedModule() {

    private var protectPage: ProtectPageHooker? = null
    private var chargeLimit: ChargeLimitHooker? = null
    private var inSystemServer = false

    override fun onSystemServerStarting(param: SystemServerStartingParam) = hookSystemServer()

    private fun hookSystemServer() {
        inSystemServer = true
        SystemServerHooker(this).hook()
    }

    override fun onPackageReady(param: PackageReadyParam) {
        // system_server may load the package too, but must not detach.
        if (inSystemServer || param.packageName != SECURITY_CENTER) return
        when (Application.getProcessName()) {
            param.applicationInfo.processName ->
                protectPage = ProtectPageHooker(this, param.classLoader).also { it.hook() }
            // Hosts PowerSaveService, which schedules every charge protection.
            "$SECURITY_CENTER.remote" ->
                chargeLimit = ChargeLimitHooker(this, param.classLoader, AtomicBoolean(), AtomicBoolean())
                    .also { it.hook() }
            else -> detach()
        }
    }

    /**
     * Runs in the old version. The state is read by [onHotReloaded] of the new version, so keep its
     * layout compatible between releases. It must not contain objects of this module's classes.
     */
    override fun onHotReloading(param: HotReloadingParam): Boolean {
        if (chargeLimit?.stop() == false) return false
        val hostClassLoader = chargeLimit?.classLoader ?: protectPage?.classLoader
        if (hostClassLoader != null) {
            param.setSavedInstanceState(arrayOf<Any?>(hostClassLoader, chargeLimit?.alwaysOpen, chargeLimit?.released))
        }
        return true
    }

    /** Runs in the new version, which receives neither [onSystemServerStarting] nor [onPackageReady] again. */
    override fun onHotReloaded(param: HotReloadedParam) {
        try {
            // Has no state to take over.
            if (param.isSystemServer) return hookSystemServer()
            // Without a state, the previous version hooked nothing in this process.
            val state = param.savedInstanceState as Array<*>? ?: return
            val (classLoader, alwaysOpen) = state
            if (alwaysOpen != null) {
                // Missing when the previous version could not release the limit yet.
                val released = state.getOrNull(2) as AtomicBoolean? ?: AtomicBoolean()
                chargeLimit = ChargeLimitHooker(this, classLoader as ClassLoader, alwaysOpen as AtomicBoolean, released)
                    .also { it.hookReloaded() }
            } else {
                // A page that is already open keeps its setting from the previous version, which still works.
                protectPage = ProtectPageHooker(this, classLoader as ClassLoader).also { it.hook() }
            }
        } finally {
            // Hooks with the same ID have already been replaced. This removes the ones no longer needed.
            param.oldHookHandles.forEach { it.unhook() }
        }
    }
}
