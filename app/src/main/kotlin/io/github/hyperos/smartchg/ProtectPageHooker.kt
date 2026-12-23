package io.github.hyperos.smartchg

import android.content.Context
import android.os.Bundle
import android.util.AttributeSet
import android.widget.ArrayAdapter
import com.highcapable.yukihookapi.hook.entity.YukiBaseHooker
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy

/** Adds the limit setting to the "Battery protection" page. */
object ProtectPageHooker : YukiBaseHooker() {

    private const val KEY_ALWAYS_PROTECT = "cb_always_charge_protect"

    override fun onHook() {
        loadHostClass("com.miui.powercenter.nightcharge.ChargeProtectFragment")
            .getDeclaredMethod("onCreatePreferences", Bundle::class.java, String::class.java)
            .hook().after { addLimitPreference(instance) }
    }

    private fun addLimitPreference(fragment: Any) {
        // The host removes this option on devices without the common protect capability.
        val always = fragment.call("findPreference", KEY_ALWAYS_PROTECT) ?: return
        val context = fragment.call("requireContext") as Context
        val stockSummary = always.call("getSummary").toString()

        fun showStockSummary(limit: Int) = always.call(
            "setSummary", stockSummary.replace(ChargeLimit.format(ChargeLimit.STOCK), ChargeLimit.format(limit))
        )

        val current = ChargeLimit.get(context.contentResolver)
        showStockSummary(current)
        val dropDown = createDropDown(context, current) { limit ->
            ChargeLimit.set(context.contentResolver, limit)
            showStockSummary(limit)
        }

        // The options' own category only accepts SingleChoicePreference.
        val category = loadHostClass("miuix.preference.PreferenceCategory")
            .getConstructor(Context::class.java, AttributeSet::class.java).newInstance(context, null)
        category.call("setTitle", module.resources.getString(R.string.limit_category))
        fragment.call("getPreferenceScreen")!!.call("addPreference", category)
        category.call("addPreference", dropDown)
    }

    /** Has no key, so the host neither persists its value nor restores it from the saved instance state. */
    private fun createDropDown(context: Context, limit: Int, onSelected: (Int) -> Unit): Any {
        val labels = ChargeLimit.OPTIONS.map(::formatOption)
        val adapter = loadHostClass("miuix.appcompat.adapter.SpinnerDoubleLineContentAdapter")
            .getConstructor(
                Context::class.java, Array<CharSequence>::class.java, Array<CharSequence>::class.java, IntArray::class.java
            )
            .newInstance(context, labels.toTypedArray<CharSequence>(), null, null)

        val type = loadHostClass("miuix.preference.DropDownPreference")
        val dropDown = type.getConstructor(Context::class.java).newInstance(context)
        dropDown.call("setTitle", module.resources.getString(R.string.limit_title))
        dropDown.call("setSummary", module.resources.getString(R.string.limit_summary))
        // setAdapter has an obfuscated name. With an adapter from outside, the labels are also the values.
        type.methods.single { it.parameterTypes.contentEquals(arrayOf(ArrayAdapter::class.java)) }
            .invoke(dropDown, adapter)
        dropDown.call("setDefaultValue", formatOption(limit))
        dropDown.setOnChange { label -> onSelected(ChargeLimit.OPTIONS[labels.indexOf(label)]) }
        return dropDown
    }

    private fun formatOption(limit: Int): String =
        if (limit == ChargeLimit.STOCK) module.resources.getString(R.string.limit_default) else ChargeLimit.format(limit)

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

    private fun loadHostClass(name: String): Class<*> = Class.forName(name, false, hostClassLoader)

    private fun Any.call(name: String, vararg args: Any?): Any? =
        javaClass.methods.first { method ->
            method.name == name && method.parameterCount == args.size &&
                method.parameterTypes.zip(args).all { (type, arg) ->
                    if (arg == null) !type.isPrimitive else type.kotlin.javaObjectType.isInstance(arg)
                }
        }.invoke(this, *args)
}
