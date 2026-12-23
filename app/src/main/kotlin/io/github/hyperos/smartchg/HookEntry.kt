package io.github.hyperos.smartchg

import com.highcapable.yukihookapi.annotation.xposed.YukiHookLibXposedEntry
import com.highcapable.yukihookapi.hook.factory.configure
import com.highcapable.yukihookapi.hook.factory.encase
import com.highcapable.yukihookapi.hook.xposed.YukiHookXposedModule

private const val SECURITY_CENTER = "com.miui.securitycenter"

@YukiHookLibXposedEntry(
    targetApiVersion = 102,
    scope = [SECURITY_CENTER],
    staticScope = true
)
object HookEntry : YukiHookXposedModule {

    override fun onInit() = configure {
        logging { tag = "SmartChgLimit" }
        dataChannel = false
    }

    override fun onHook() = encase {
        loadApp(SECURITY_CENTER) {
            withProcess(mainProcessName) { loadHooker(ProtectPageHooker) }
            // Hosts PowerSaveService, which schedules every charge protection.
            withProcess("$SECURITY_CENTER.remote") { loadHooker(ChargeLimitHooker) }
        }
    }
}
