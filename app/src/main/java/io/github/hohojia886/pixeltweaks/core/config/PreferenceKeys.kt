package io.github.hohojia886.pixeltweaks.core.config

/**
 * Single source of truth for every preference and IPC extra key used across PixelTweaks.
 *
 * Shared by the companion Settings UI, CE/DE storage, `RemotePreferences`, IPC broadcasts,
 * and all hooked target processes. Key string values must remain stable across releases
 * so existing user configurations migrate seamlessly.
 */
object PreferenceKeys {

    /** Monotonically increasing revision token used to reconcile RemotePreferences against DE storage. */
    const val PREFS_REVISION = "_prefs_revision"

    /** Generic broadcast extra field names shared by single-setting update intents. */
    const val EXTRA_KEY = "key"
    const val EXTRA_VALUE = "value"

    const val EXTRA_BATTERY_CYCLES = "battery_cycles"
    const val EXTRA_BATTERY_RATED = "battery_rated"
    const val EXTRA_BATTERY_ESTIMATED = "battery_estimated"
    const val EXTRA_BATTERY_HEALTH_CAP_INDEX = "battery_health_cap_index"
    const val EXTRA_BATTERY_OVERALL_HEALTH = "battery_overall_health"
    const val EXTRA_BATTERY_TEMP = "battery_temp"
    const val EXTRA_BATTERY_RESISTANCE_AVG = "battery_resistance_avg"
    const val EXTRA_BATTERY_RESISTANCE_NOW = "battery_resistance_now"
    const val EXTRA_BATTERY_HEALTH_IMP_INDEX = "battery_health_imp_index"
    const val EXTRA_BATTERY_SERIAL_NUMBER = "battery_serial_number"
    const val EXTRA_BATTERY_FIRST_USAGE = "battery_first_usage"
    const val EXTRA_BATTERY_AGE = "battery_age"
    const val EXTRA_BATTERY_AAFV_OFFSET = "battery_aafv_offset"

    /** Feature toggles across Status Bar, Interface, Quick Settings, Gestures, Security, and Battery UI. */
    const val APP_LANGUAGE = "app_language"
    const val ENABLE_BATTERY_INFO = "enable_battery_info"
    const val ENABLE_CAMERA_ENERGY_RING = "enable_camera_energy_ring"
    const val ENABLE_CLEAR_ALL = "enable_clear_all"
    const val ENABLE_NETWORK_TRAFFIC = "enable_network_traffic"
    const val ENABLE_STATUSBAR_BATTERY_PERCENT = "enable_statusbar_battery_percent"
    const val ENABLE_HIDE_VPN_ICON = "enable_hide_vpn_icon"
    const val ENABLE_UNRESTRICTED_SCREENSHOTS = "enable_unrestricted_screenshots"
    const val ENABLE_QS_WIFI_FIX = "enable_qs_wifi_fix"
    const val ENABLE_QQS_BRIGHTNESS_SLIDER = "enable_qqs_brightness_slider"
    const val ENABLE_QS_AUTO_BRIGHTNESS = "enable_qs_auto_brightness"
    const val ENABLE_PIN_ONGOING_NOTIFICATIONS = "enable_pin_ongoing_notifications"
    const val ENABLE_LOCKSCREEN_CHARGING_DETAILS = "enable_lockscreen_charging_details"
    const val ENABLE_DT_LAUNCHER = "enable_dt_launcher"
    const val ENABLE_DT_LOCKSCREEN = "enable_dt_lockscreen"
    const val ENABLE_DT_STATUSBAR = "enable_dt_statusbar"
    const val ENABLE_EASY_UNLOCK = "enable_easy_unlock"
    const val ENABLE_EASY_UNLOCK_REBOOT = "enable_easy_unlock_reboot"
    const val ENABLE_TABLET_MODE = "enable_tablet_mode"
    const val IS_FIRST_UNLOCK_DONE = "is_first_unlock_done"

    /** Numerical and sub-feature configuration parameters. */
    const val NETWORK_TRAFFIC_INTERVAL = "network_traffic_interval"
    const val NETWORK_TRAFFIC_FONT_SIZE = "network_traffic_font_size"
    const val NETWORK_TRAFFIC_THRESHOLD = "network_traffic_threshold"
    const val EXPECTED_PASS_LEN = "expected_pass_len"
    const val RING_RADIUS_OFFSET = "ring_radius_offset"
    const val RING_STROKE_WIDTH = "ring_stroke_width"
    const val RING_ONLY_CHARGING = "ring_only_charging"
    const val ENABLE_RING_ROTATION = "enable_ring_rotation"

    /** Security bypass states and expiration timestamps. */
    const val ALLOW_DOWNGRADE = "allow_downgrade"
    const val BYPASS_SIGNATURE = "bypass_signature"
    const val DOWNGRADE_TIMESTAMP = "downgrade_timestamp"
    const val SIGNATURE_TIMESTAMP = "signature_timestamp"

    /** Debug logging master toggle and category filters. */
    const val ENABLE_MASTER_LOG = "enable_master_log"
    const val LOG_SECURITY = "log_security"
    const val LOG_INTERFACE = "log_interface"
    const val LOG_GESTURES = "log_gestures"
    const val LOG_QUICK_SETTINGS = "log_quick_settings"
}
