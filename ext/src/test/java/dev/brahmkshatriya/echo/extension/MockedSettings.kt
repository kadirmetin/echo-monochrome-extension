package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.common.settings.Settings

class MockedSettings(strings: Map<String, String> = emptyMap()) : Settings {
    private val strings = strings.toMutableMap()

    override fun getBoolean(key: String): Boolean? = null

    override fun getInt(key: String): Int? = null

    override fun getString(key: String): String? = strings[key]

    override fun getStringSet(key: String): Set<String>? = null

    override fun putBoolean(key: String, value: Boolean?) {}

    override fun putInt(key: String, value: Int?) {}

    override fun putString(key: String, value: String?) {
        if (value == null) strings.remove(key) else strings[key] = value
    }

    override fun putStringSet(key: String, value: Set<String>?) {}

}