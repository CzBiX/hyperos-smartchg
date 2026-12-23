package io.github.hyperos.smartchg

import android.content.ContentResolver
import android.net.Uri
import android.provider.Settings
import java.text.NumberFormat
import kotlin.math.abs

/**
 * The user's limit for MODE_ALWAYS.
 *
 * Stored next to the host's own protect mode in Settings.Secure of user 0, which every
 * Security Center process can read, write and observe.
 */
object ChargeLimit {

    const val STOCK = 80
    val OPTIONS = (50..75 step 5) + STOCK

    private const val KEY_LIMIT = "hyperos_smartchg_always_limit"
    private const val KEY_PROTECT_MODE = "security_pc_secure_protect_mode_key"
    private const val MODE_INTELLECT = 1
    private const val MODE_ALWAYS = 2
    private const val USER_SYSTEM = 0

    private val int = Int::class.javaPrimitiveType
    private val getIntForUser = Settings.Secure::class.java.getMethod(
        "getIntForUser", ContentResolver::class.java, String::class.java, int, int
    )
    private val putIntForUser = Settings.Secure::class.java.getMethod(
        "putIntForUser", ContentResolver::class.java, String::class.java, int, int
    )

    val uri: Uri get() = Settings.Secure.getUriFor(KEY_LIMIT)

    /** The option closest to the stored value, which may come from a version with other options. */
    fun get(resolver: ContentResolver): Int {
        val stored = getInt(resolver, KEY_LIMIT, STOCK)
        return OPTIONS.minBy { abs(it - stored) }
    }

    fun set(resolver: ContentResolver, limit: Int) {
        putIntForUser.invoke(null, resolver, KEY_LIMIT, limit, USER_SYSTEM)
    }

    fun isAlwaysMode(resolver: ContentResolver) =
        getInt(resolver, KEY_PROTECT_MODE, MODE_INTELLECT) == MODE_ALWAYS

    /** Same formatting as the host, so its "80%" can be found and replaced in any locale. */
    fun format(limit: Int): String = NumberFormat.getPercentInstance().format(limit / 100.0)

    private fun getInt(resolver: ContentResolver, key: String, default: Int) =
        getIntForUser.invoke(null, resolver, key, default, USER_SYSTEM) as Int
}
