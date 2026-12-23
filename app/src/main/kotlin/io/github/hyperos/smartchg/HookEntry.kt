package io.github.hyperos.smartchg

import android.app.Application
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam

const val LOG_TAG = "SmartChgLimit"

const val SECURITY_CENTER = "com.miui.securitycenter"

/** Listed in META-INF/xposed/java_init.list. */
class HookEntry : XposedModule() {

    override fun onPackageReady(param: PackageReadyParam) {
        if (param.packageName != SECURITY_CENTER) return
        when (Application.getProcessName()) {
            param.applicationInfo.processName -> ProtectPageHooker(this, param.classLoader).hook()
            // Hosts PowerSaveService, which schedules every charge protection.
            "$SECURITY_CENTER.remote" -> ChargeLimitHooker(this, param.classLoader).hook()
        }
    }
}
