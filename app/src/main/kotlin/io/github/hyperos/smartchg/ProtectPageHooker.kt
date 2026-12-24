package io.github.hyperos.smartchg

import android.content.Context
import android.content.res.Resources
import android.os.Bundle
import android.util.AttributeSet
import android.widget.ArrayAdapter
import io.github.libxposed.api.XposedModule
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy

/** Adds the limit setting to the "Battery protection" page. */
class ProtectPageHooker(private val module: XposedModule, val classLoader: ClassLoader) {

    private companion object {
        const val KEY_ALWAYS_PROTECT = "cb_always_charge_protect"
    }

    fun hook() {
        val onCreatePreferences = loadHostClass("com.miui.powercenter.nightcharge.ChargeProtectFragment")
            .getDeclaredMethod("onCreatePreferences", Bundle::class.java, String::class.java)
        module.hook(onCreatePreferences).setId(HOOK_ID).intercept { chain ->
            val result = chain.proceed()
            addLimitPreference(chain.thisObject)
            result
        }
    }

    private fun addLimitPreference(fragment: Any) {
        // The host removes this option on devices without the common protect capability.
        val always = fragment.call("findPreference", KEY_ALWAYS_PROTECT) ?: return
        val context = fragment.call("requireContext") as Context
        val resources = context.packageManager
            .getResourcesForApplication(module.moduleApplicationInfo, context.resources.configuration)
        val stockSummary = always.call("getSummary").toString()

        fun showStockSummary(limit: Int) = always.call(
            "setSummary", stockSummary.replace(ChargeLimit.format(ChargeLimit.STOCK), ChargeLimit.format(limit))
        )

        val current = ChargeLimit.get(context.contentResolver)
        showStockSummary(current)
        val dropDown = createDropDown(context, resources, current) { limit ->
            ChargeLimit.set(context.contentResolver, limit)
            showStockSummary(limit)
        }

        // The options' own category only accepts SingleChoicePreference.
        val category = loadHostClass("miuix.preference.PreferenceCategory")
            .getConstructor(Context::class.java, AttributeSet::class.java).newInstance(context, null)
        category.call("setTitle", resources.getString(R.string.limit_category))
        fragment.call("getPreferenceScreen")!!.call("addPreference", category)
        category.call("addPreference", dropDown)
    }

    /** Has no key, so the host neither persists its value nor restores it from the saved instance state. */
    private fun createDropDown(context: Context, resources: Resources, limit: Int, onSelected: (Int) -> Unit): Any {
        val labels = ChargeLimit.OPTIONS.map { formatOption(resources, it) }
        val adapter = loadHostClass("miuix.appcompat.adapter.SpinnerDoubleLineContentAdapter")
            .getConstructor(
                Context::class.java, Array<CharSequence>::class.java, Array<CharSequence>::class.java, IntArray::class.java
            )
            .newInstance(context, labels.toTypedArray<CharSequence>(), null, null)

        val type = loadHostClass("miuix.preference.DropDownPreference")
        val dropDown = type.getConstructor(Context::class.java).newInstance(context)
        dropDown.call("setTitle", resources.getString(R.string.limit_title))
        dropDown.call("setSummary", resources.getString(R.string.limit_summary))
        // setAdapter has an obfuscated name. With an adapter from outside, the labels are also the values.
        type.methods.single { it.parameterTypes.contentEquals(arrayOf(ArrayAdapter::class.java)) }
            .invoke(dropDown, adapter)
        dropDown.call("setDefaultValue", formatOption(resources, limit))
        dropDown.setOnChange { label -> onSelected(ChargeLimit.OPTIONS[labels.indexOf(label)]) }
        return dropDown
    }

    private fun formatOption(resources: Resources, limit: Int): String =
        if (limit == ChargeLimit.STOCK) resources.getString(R.string.limit_default) else ChargeLimit.format(limit)

    /** The listener interface has an obfuscated name, so take it from the setter. */
    private fun Any.setOnChange(action: (Any?) -> Unit) {
        val setter = javaClass.methods.first { it.name == "setOnPreferenceChangeListener" }
        val type = setter.parameterTypes.single()
        val handler = InvocationHandler { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args[0]
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "LimitChangeListener"
                else -> {
                    action(args[1])
                    true
                }
            }
        }
        setter.invoke(this, Proxy.newProxyInstance(type.classLoader, arrayOf(type), handler))
    }

    private fun loadHostClass(name: String): Class<*> = Class.forName(name, false, classLoader)

    private fun Any.call(name: String, vararg args: Any?): Any? =
        javaClass.methods.first { method ->
            method.name == name && method.parameterCount == args.size &&
                method.parameterTypes.zip(args).all { (type, arg) ->
                    if (arg == null) !type.isPrimitive else type.kotlin.javaObjectType.isInstance(arg)
                }
        }.invoke(this, *args)
}
