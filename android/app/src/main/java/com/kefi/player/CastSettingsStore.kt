package com.kefi.player

import android.content.Context

object CastSettingsStore {

    const val DEFAULT_HA_URL = "http://192.168.100.22:8123"
    const val DEFAULT_OUTPUT_TARGET = "phone"
    const val TARGET_PHONE = "phone"
    const val TARGET_H30 = "h30"

    data class Settings(
        val haUrl: String = DEFAULT_HA_URL,
        val haToken: String = "",
        val outputTarget: String = DEFAULT_OUTPUT_TARGET,
    )

    private const val PREFS_NAME = "kefi.player"
    private const val KEY_HA_URL = "cast.haUrl"
    private const val KEY_HA_TOKEN = "cast.haToken"
    private const val KEY_OUTPUT_TARGET = "cast.outputTarget"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun normalizeHaUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        return if (
            trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "http://$trimmed"
        }
    }

    fun load(context: Context): Settings = Settings(
        haUrl = getHaUrl(context),
        haToken = getHaToken(context),
        outputTarget = getOutputTarget(context),
    )

    fun getHaUrl(context: Context): String {
        val raw = prefs(context).getString(KEY_HA_URL, null) ?: return DEFAULT_HA_URL
        return normalizeHaUrl(raw).ifBlank { DEFAULT_HA_URL }
    }

    fun getHaToken(context: Context): String =
        prefs(context).getString(KEY_HA_TOKEN, "")?.trim().orEmpty()

    fun getOutputTarget(context: Context): String {
        val target = prefs(context).getString(KEY_OUTPUT_TARGET, DEFAULT_OUTPUT_TARGET)
        return if (target == TARGET_H30) TARGET_H30 else DEFAULT_OUTPUT_TARGET
    }

    fun saveHaUrl(context: Context, haUrl: String) {
        val normalized = normalizeHaUrl(haUrl)
        prefs(context).edit().putString(KEY_HA_URL, normalized).apply()
    }

    fun saveHaToken(context: Context, haToken: String) {
        prefs(context).edit().putString(KEY_HA_TOKEN, haToken.trim()).apply()
    }

    fun saveOutputTarget(context: Context, target: String) {
        val normalized = if (target == TARGET_H30) TARGET_H30 else DEFAULT_OUTPUT_TARGET
        prefs(context).edit().putString(KEY_OUTPUT_TARGET, normalized).apply()
    }

    fun save(
        context: Context,
        haUrl: String? = null,
        haToken: String? = null,
        outputTarget: String? = null,
    ) {
        val editor = prefs(context).edit()
        if (haUrl != null) editor.putString(KEY_HA_URL, normalizeHaUrl(haUrl))
        if (haToken != null) editor.putString(KEY_HA_TOKEN, haToken.trim())
        if (outputTarget != null) {
            editor.putString(
                KEY_OUTPUT_TARGET,
                if (outputTarget == TARGET_H30) TARGET_H30 else DEFAULT_OUTPUT_TARGET,
            )
        }
        editor.apply()
    }
}
