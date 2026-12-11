package io.github.mangi.eta.config

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 破甲相关的 Prefs 读取。
 *
 * armorRetryMax 有边界逻辑：必须 clamp 到 0..3。负数会让重试失效，
 * 超大会放大延迟而收益递减。
 */
class PrefsArmorTest {

    @After
    fun detach() {
        Prefs.attachRemote(null)
    }

    @Test
    fun armorRetryMaxDefaultsToThree() {
        Prefs.attachRemote(intPreferences(null))
        assertEquals(3, Prefs.armorRetryMax())
    }

    @Test
    fun armorRetryMaxClampsToValidRange() {
        Prefs.attachRemote(intPreferences(-5))
        assertEquals("负数必须被夹到 0", 0, Prefs.armorRetryMax())

        Prefs.attachRemote(intPreferences(0))
        assertEquals(0, Prefs.armorRetryMax())

        Prefs.attachRemote(intPreferences(2))
        assertEquals(2, Prefs.armorRetryMax())

        Prefs.attachRemote(intPreferences(99))
        assertEquals("超过上限必须被夹到 3", 3, Prefs.armorRetryMax())
    }

    /** 只回应重试上限键的假 SharedPreferences。 */
    private fun intPreferences(value: Int?): SharedPreferences =
        Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { proxy, method, arguments ->
            when (method.name) {
                "getInt" -> {
                    val key = arguments?.get(0) as String
                    if (key == Prefs.Keys.AGENT_ARMOR_RETRY_MAX) value ?: arguments[1] else arguments[1]
                }
                "getBoolean" -> arguments?.get(1)
                "getString" -> arguments?.getOrNull(1)
                "contains" -> value != null
                "equals" -> proxy === arguments?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "ArmorIntPreferences"
                else -> arguments?.getOrNull(1)
            }
        } as SharedPreferences
}
