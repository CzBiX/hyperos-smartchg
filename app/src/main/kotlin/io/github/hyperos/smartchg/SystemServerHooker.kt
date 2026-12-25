package io.github.hyperos.smartchg

import io.github.libxposed.api.XposedModule

/**
 * Rewrites the hard-coded 80% that system_server sends once, 20 seconds after MiuiBatteryIntelligence
 * has started. It would otherwise replace the user's limit when Security Center was faster.
 *
 * Needs no state: system_server only sends this command in MODE_ALWAYS and while the periodic full
 * charge is not due. Limit changes are applied by [ChargeLimitHooker].
 */
class SystemServerHooker(private val module: XposedModule) {

    private companion object {
        // 0x500011. Unlike Security Center, system_server sends it as a decimal number.
        const val STOCK_OPEN = "5242897"
    }

    fun hook() {
        module.hook(SmartCharge.setMiChargePath).setId(HOOK_ID).intercept { chain ->
            if (chain.getArg(0) != SmartCharge.PATH || chain.getArg(1) != STOCK_OPEN) {
                return@intercept chain.proceed()
            }
            val resolver = SmartCharge.currentApplication?.contentResolver
                ?: return@intercept chain.proceed()
            SmartCharge.proceedWithLimit(module, chain, resolver)
        }
    }
}
