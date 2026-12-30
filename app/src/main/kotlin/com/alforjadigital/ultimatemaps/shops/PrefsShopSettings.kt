package com.alforjadigital.ultimatemaps.shops

import android.content.Context
import android.content.SharedPreferences
import com.alforjadigital.ultimatemaps.core.shops.ShopSettings
import com.alforjadigital.ultimatemaps.settings.backup.SettingsReloadable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** [ShopSettings] over SharedPreferences. On by default: the file comes with the catalog of maps and adds no connection of its own. */
class PrefsShopSettings(private val prefs: SharedPreferences) : ShopSettings, SettingsReloadable {
    constructor(context: Context) : this(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE))

    private val state = MutableStateFlow(read())
    override val enabled: StateFlow<Boolean> get() = state

    fun set(on: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, on).apply()
        state.value = on
    }

    override fun reload() {
        state.value = read()
    }

    private fun read() = runCatching { prefs.getBoolean(KEY_ENABLED, true) }.getOrDefault(true)

    companion object {
        const val PREFS = "mapas_shops"
        const val KEY_ENABLED = "enabled"
    }
}
