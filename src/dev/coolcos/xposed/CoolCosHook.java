package dev.coolcos.xposed;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import dev.coolcos.xposed.launcher.ColorOsLauncherFix;
import dev.coolcos.xposed.lockscreen.WpLockScreenHook;

/**
 * Single LSPosed entry point for CoolCOS.
 * Lazily dispatches each target system package to its isolated feature hook.
 */
public final class CoolCosHook implements IXposedHookLoadPackage {
    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || lpparam.packageName == null) {
            return;
        }
        if ("com.android.launcher".equals(lpparam.packageName)) {
            new ColorOsLauncherFix().handleLoadPackage(lpparam);
        } else if ("com.android.systemui".equals(lpparam.packageName)) {
            new WpLockScreenHook().handleLoadPackage(lpparam);
        }
    }
}
