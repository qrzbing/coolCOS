package dev.coolcos.xposed;

/** Shared preference and broadcast contract between CoolCOS UI and hooked system processes. */
public final class CoolCosPrefs {
    public static final String MODULE_PKG = "dev.coolcos.xposed";
    public static final String SYSTEMUI_PKG = "com.android.systemui";
    public static final String PREFS_NAME = "coolcos_prefs";
    public static final String KEY_LOCK_ICON_PACK = "lock_icon_pack";
    public static final String KEY_LOCK_CORNER_ACTION = "lock_corner_action";
    /** Wake-up signal only: SystemUI always re-reads trusted XSharedPreferences on receipt. */
    public static final String ACTION_CONFIG_CHANGED = "dev.coolcos.xposed.ACTION_CONFIG_CHANGED";

    private CoolCosPrefs() {}
}
