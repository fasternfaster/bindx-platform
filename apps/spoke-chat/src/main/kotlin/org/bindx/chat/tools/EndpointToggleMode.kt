package org.bindx.chat.tools

import android.content.SharedPreferences

/**
 * Three-state toggle for settings whose behavior differs between local on-device models
 * and Web API endpoints (`SPOKE-19`, `SPOKE-19.1`).
 */
internal enum class LocalScopeToggle(val wireValue: String) {
    OFF("off"),
    ON("on"),
    LOCAL("local"),
    ;

    /** True when this setting takes effect for a turn on a local vs Web API model. */
    fun isActive(isLocalModel: Boolean): Boolean = when (this) {
        OFF -> false
        ON -> true
        LOCAL -> isLocalModel
    }

    /** True when the control is in any non-off state (`ON` or `LOCAL`). */
    fun isEnabled(): Boolean = this != OFF

    /** JSON-compatible representation preserving binary booleans for `OFF`/`ON`. */
    fun toSettingsJsonValue(): Any = when (this) {
        OFF -> false
        ON -> true
        LOCAL -> wireValue
    }

    companion object {
        fun fromBoolean(on: Boolean): LocalScopeToggle = if (on) ON else OFF

        fun parse(raw: Any?): LocalScopeToggle? = when (raw) {
            is LocalScopeToggle -> raw
            is Boolean -> fromBoolean(raw)
            is String -> when (raw.trim().lowercase()) {
                "off", "false" -> OFF
                "on", "true" -> ON
                "local" -> LOCAL
                else -> null
            }
            else -> null
        }
    }
}

/**
 * Three-state toggle for tools and tool gates that can be enabled unconditionally
 * or restricted to Web API model turns (`SPOKE-19`, `SPOKE-19.2`).
 */
internal enum class ApiScopeToggle(val wireValue: String) {
    OFF("off"),
    ON("on"),
    API("api"),
    ;

    /** True when this tool or gate may be offered for a turn on a local vs Web API model. */
    fun isActive(isLocalModel: Boolean): Boolean = when (this) {
        OFF -> false
        ON -> true
        API -> !isLocalModel
    }

    /** True when the control is in any non-off state (`ON` or `API`). */
    fun isEnabled(): Boolean = this != OFF

    /** JSON-compatible representation preserving binary booleans for `OFF`/`ON`. */
    fun toSettingsJsonValue(): Any = when (this) {
        OFF -> false
        ON -> true
        API -> wireValue
    }

    companion object {
        fun fromBoolean(on: Boolean): ApiScopeToggle = if (on) ON else OFF

        fun parse(raw: Any?): ApiScopeToggle? = when (raw) {
            is ApiScopeToggle -> raw
            is Boolean -> fromBoolean(raw)
            is String -> when (raw.trim().lowercase()) {
                "off", "false" -> OFF
                "on", "true" -> ON
                "api" -> API
                else -> null
            }
            else -> null
        }
    }
}

/**
 * Reads and writes endpoint-aware three-state preferences while keeping the legacy
 * boolean preference key in sync so older callers and binary downgrades stay compatible.
 */
internal object EndpointTogglePrefs {
    private const val MODE_SUFFIX = "_mode"

    fun modeKey(key: String): String = "$key$MODE_SUFFIX"

    fun readLocalScope(
        prefs: SharedPreferences,
        key: String,
        defaultOn: Boolean = false,
    ): LocalScopeToggle {
        val rawMode = runCatching { prefs.getString(modeKey(key), null) }.getOrNull()
        LocalScopeToggle.parse(rawMode)?.let { return it }
        val legacyOn = runCatching { prefs.getBoolean(key, defaultOn) }.getOrDefault(defaultOn)
        return LocalScopeToggle.fromBoolean(legacyOn)
    }

    fun writeLocalScope(
        editor: SharedPreferences.Editor,
        key: String,
        value: LocalScopeToggle,
    ): SharedPreferences.Editor = editor
        .putString(modeKey(key), value.wireValue)
        .putBoolean(key, value.isEnabled())

    fun readApiScope(
        prefs: SharedPreferences,
        key: String,
        defaultOn: Boolean = false,
    ): ApiScopeToggle {
        val rawMode = runCatching { prefs.getString(modeKey(key), null) }.getOrNull()
        ApiScopeToggle.parse(rawMode)?.let { return it }
        val legacyOn = runCatching { prefs.getBoolean(key, defaultOn) }.getOrDefault(defaultOn)
        return ApiScopeToggle.fromBoolean(legacyOn)
    }

    fun writeApiScope(
        editor: SharedPreferences.Editor,
        key: String,
        value: ApiScopeToggle,
    ): SharedPreferences.Editor = editor
        .putString(modeKey(key), value.wireValue)
        .putBoolean(key, value.isEnabled())
}
