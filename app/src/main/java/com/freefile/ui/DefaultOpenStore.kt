package com.freefile.ui

import android.content.Context

/** Stores the user's preferred action per extension for the Open With page. */
class DefaultOpenStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun get(extension: String): String? = preferences.getString(key(extension), null)

    fun set(extension: String, actionId: String) {
        if (extension.isBlank() || actionId.isBlank()) return
        preferences.edit().putString(key(extension), actionId).apply()
    }

    fun remove(extension: String) {
        preferences.edit().remove(key(extension)).apply()
    }

    /** 全部扩展名 → 首选操作，供设置页统一管理。 */
    fun all(): Map<String, String> = preferences.all.entries
        .filter { it.key.startsWith(PREFIX) && it.value is String }
        .associate { it.key.removePrefix(PREFIX) to it.value as String }
        .toSortedMap()

    private fun key(extension: String) = PREFIX + extension.lowercase()

    private companion object {
        const val PREFS = "open_with_defaults"
        const val PREFIX = "ext_"
    }
}
