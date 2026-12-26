package io.github.hohojia886.pixeltweaks.core.config

/**
 * Enumerates canonical value types stored for known preference keys.
 * Used during cross-process parsing so values retain consistent types across Intent extras and Bundles.
 */
enum class PrefValueType {
    BOOLEAN,
    INT,
    FLOAT,
    LONG,
    STRING,
}

/**
 * Single source of truth for default preference values across the companion UI,
 * Direct Boot seeding, IPC sync payloads, and hooked processes.
 *
 * Centralizing defaults here eliminates drift across repositories, receivers, and hooks,
 * while preventing callers from conflating "missing from RemotePreferences" with an active setting.
 */
object PreferenceDefaults {

    /** User-configurable defaults seeded into CE/DE storage on first initialization. */
    val SEED_DEFAULTS: Map<String, Any> = linkedMapOf(
        PreferenceKeys.APP_LANGUAGE to "",
        PreferenceKeys.ENABLE_NETWORK_TRAFFIC to true,
        PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT to false,
        PreferenceKeys.ENABLE_HIDE_VPN_ICON to false,
        PreferenceKeys.NETWORK_TRAFFIC_INTERVAL to 1,
        PreferenceKeys.NETWORK_TRAFFIC_FONT_SIZE to 8f,
        PreferenceKeys.NETWORK_TRAFFIC_THRESHOLD to 1,
        PreferenceKeys.ENABLE_CAMERA_ENERGY_RING to false,
        PreferenceKeys.RING_ONLY_CHARGING to false,
        PreferenceKeys.ENABLE_RING_ROTATION to false,
        PreferenceKeys.RING_RADIUS_OFFSET to 0f,
        PreferenceKeys.RING_STROKE_WIDTH to 2.0f,
        PreferenceKeys.ENABLE_BATTERY_INFO to false,
        PreferenceKeys.ENABLE_CLEAR_ALL to true,
        PreferenceKeys.ENABLE_TABLET_MODE to false,
        PreferenceKeys.ENABLE_QS_WIFI_FIX to true,
        PreferenceKeys.ENABLE_QQS_BRIGHTNESS_SLIDER to false,
        PreferenceKeys.ENABLE_QS_AUTO_BRIGHTNESS to false,
        PreferenceKeys.ENABLE_PIN_ONGOING_NOTIFICATIONS to false,
        PreferenceKeys.ENABLE_LOCKSCREEN_CHARGING_DETAILS to false,
        PreferenceKeys.ENABLE_DT_LAUNCHER to true,
        PreferenceKeys.ENABLE_DT_LOCKSCREEN to true,
        PreferenceKeys.ENABLE_DT_STATUSBAR to true,
        PreferenceKeys.ENABLE_EASY_UNLOCK to true,
        PreferenceKeys.ENABLE_EASY_UNLOCK_REBOOT to false,
        PreferenceKeys.ENABLE_UNRESTRICTED_SCREENSHOTS to true,
        PreferenceKeys.ALLOW_DOWNGRADE to false,
        PreferenceKeys.BYPASS_SIGNATURE to false,
        PreferenceKeys.ENABLE_MASTER_LOG to false,
        PreferenceKeys.LOG_SECURITY to true,
        PreferenceKeys.LOG_INTERFACE to true,
        PreferenceKeys.LOG_GESTURES to true,
        PreferenceKeys.LOG_QUICK_SETTINGS to true,
    )

    private val BOOLEAN_DEFAULTS: Map<String, Boolean> = mapOf(
        PreferenceKeys.ENABLE_BATTERY_INFO to false,
        PreferenceKeys.ENABLE_CAMERA_ENERGY_RING to false,
        PreferenceKeys.RING_ONLY_CHARGING to false,
        PreferenceKeys.ENABLE_RING_ROTATION to false,
        PreferenceKeys.ENABLE_CLEAR_ALL to true,
        PreferenceKeys.ENABLE_TABLET_MODE to false,
        PreferenceKeys.ENABLE_NETWORK_TRAFFIC to true,
        PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT to false,
        PreferenceKeys.ENABLE_HIDE_VPN_ICON to false,
        PreferenceKeys.ENABLE_UNRESTRICTED_SCREENSHOTS to true,
        PreferenceKeys.ENABLE_QS_WIFI_FIX to true,
        PreferenceKeys.ENABLE_QQS_BRIGHTNESS_SLIDER to false,
        PreferenceKeys.ENABLE_QS_AUTO_BRIGHTNESS to false,
        PreferenceKeys.ENABLE_PIN_ONGOING_NOTIFICATIONS to false,
        PreferenceKeys.ENABLE_LOCKSCREEN_CHARGING_DETAILS to false,
        PreferenceKeys.ENABLE_DT_LAUNCHER to true,
        PreferenceKeys.ENABLE_DT_LOCKSCREEN to true,
        PreferenceKeys.ENABLE_DT_STATUSBAR to true,
        PreferenceKeys.ENABLE_EASY_UNLOCK to true,
        PreferenceKeys.ENABLE_EASY_UNLOCK_REBOOT to false,
        PreferenceKeys.IS_FIRST_UNLOCK_DONE to false,
        PreferenceKeys.ALLOW_DOWNGRADE to false,
        PreferenceKeys.BYPASS_SIGNATURE to false,
        PreferenceKeys.ENABLE_MASTER_LOG to false,
        PreferenceKeys.LOG_SECURITY to true,
        PreferenceKeys.LOG_INTERFACE to true,
        PreferenceKeys.LOG_GESTURES to true,
        PreferenceKeys.LOG_QUICK_SETTINGS to true,
    )

    private val INT_DEFAULTS: Map<String, Int> = mapOf(
        PreferenceKeys.NETWORK_TRAFFIC_INTERVAL to 1,
        PreferenceKeys.NETWORK_TRAFFIC_THRESHOLD to 1,
        PreferenceKeys.EXPECTED_PASS_LEN to -1,
    )

    private val FLOAT_DEFAULTS: Map<String, Float> = mapOf(
        PreferenceKeys.NETWORK_TRAFFIC_FONT_SIZE to 8f,
        PreferenceKeys.RING_RADIUS_OFFSET to 0f,
        PreferenceKeys.RING_STROKE_WIDTH to 2.0f,
    )

    private val LONG_DEFAULTS: Map<String, Long> = mapOf(
        PreferenceKeys.DOWNGRADE_TIMESTAMP to 0L,
        PreferenceKeys.SIGNATURE_TIMESTAMP to 0L,
        PreferenceKeys.PREFS_REVISION to 0L,
    )

    private val STRING_DEFAULTS: Map<String, String> = mapOf(
        PreferenceKeys.APP_LANGUAGE to "",
    )

    /** Ordered set of all preference keys carried in full-sync IPC broadcasts. */
    val ALL_SYNC_KEYS: Set<String> = linkedSetOf<String>().apply {
        addAll(BOOLEAN_DEFAULTS.keys)
        addAll(INT_DEFAULTS.keys)
        addAll(FLOAT_DEFAULTS.keys)
        addAll(LONG_DEFAULTS.keys)
        addAll(STRING_DEFAULTS.keys)
    }

    /**
     * Resolves the canonical [PrefValueType] for a recognized preference [key], or null if unknown.
     *
     * @param key Preference key defined in [PreferenceKeys].
     * @return Matching [PrefValueType], or null when [key] is not registered.
     */
    fun valueTypeOf(key: String): PrefValueType? = when {
        key in BOOLEAN_DEFAULTS -> PrefValueType.BOOLEAN
        key in INT_DEFAULTS -> PrefValueType.INT
        key in FLOAT_DEFAULTS -> PrefValueType.FLOAT
        key in LONG_DEFAULTS -> PrefValueType.LONG
        key in STRING_DEFAULTS -> PrefValueType.STRING
        else -> null
    }

    /**
     * Returns the default boolean value registered for [key], falling back to [fallback] if unregistered.
     *
     * @param key Preference key identifier.
     * @param fallback Fallback boolean used when [key] has no explicit entry.
     * @return Canonical default boolean value.
     */
    fun defaultBoolean(key: String, fallback: Boolean = false): Boolean = BOOLEAN_DEFAULTS[key] ?: fallback

    /**
     * Returns the default integer value registered for [key], falling back to [fallback] if unregistered.
     *
     * @param key Preference key identifier.
     * @param fallback Fallback integer used when [key] has no explicit entry.
     * @return Canonical default integer value.
     */
    fun defaultInt(key: String, fallback: Int = 0): Int = INT_DEFAULTS[key] ?: fallback

    /**
     * Returns the default float value registered for [key], falling back to [fallback] if unregistered.
     *
     * @param key Preference key identifier.
     * @param fallback Fallback float used when [key] has no explicit entry.
     * @return Canonical default float value.
     */
    fun defaultFloat(key: String, fallback: Float = 0f): Float = FLOAT_DEFAULTS[key] ?: fallback

    /**
     * Returns the default long value registered for [key], falling back to [fallback] if unregistered.
     *
     * @param key Preference key identifier.
     * @param fallback Fallback long used when [key] has no explicit entry.
     * @return Canonical default long value.
     */
    fun defaultLong(key: String, fallback: Long = 0L): Long = LONG_DEFAULTS[key] ?: fallback

    /**
     * Returns the default string value registered for [key], falling back to [fallback] if unregistered.
     *
     * @param key Preference key identifier.
     * @param fallback Fallback string used when [key] has no explicit entry.
     * @return Canonical default string value.
     */
    fun defaultString(key: String, fallback: String = ""): String = STRING_DEFAULTS[key] ?: fallback
}
