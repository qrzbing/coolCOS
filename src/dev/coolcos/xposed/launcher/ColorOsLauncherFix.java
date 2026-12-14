package dev.coolcos.xposed.launcher;

import android.app.ActivityManager;
import android.content.Intent;
import android.util.Log;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * LSPosed hook targeting ColorOS 16 OplusLauncher (com.android.launcher).
 *
 * Fixes two ColorOS regressions for third-party launchers (FallbackSwipeHandler):
 * 1. Instant home return: skips CustomRectFSpringAnim to end as soon as the third-party
 *    home task surface appears (handleHomeTaskAppeared), shows the home surface immediately
 *    at full alpha, avoids waiting ~400ms for invisible FallbackRecentsView page scrolling
 *    (STATE_RECENTS_SCROLLING_FINISHED), and keeps a fast spring fallback (~80ms).
 * 2. Swipe-up-to-floating-window ("小窗模式"): binds RecentsActivity's already-present
 *    rapid_trigger_panel (TriggerPanelView) in OplusBaseSwipeUpHandler.onActivityInit(),
 *    lifts the Flip-only guard in canSupportedRapidReaction(), and finishes zoom without
 *    leaving RecentsActivity on top of the third-party launcher.
 */
public final class ColorOsLauncherFix implements IXposedHookLoadPackage {
    private static final String TAG = "ColorOsLauncherFix";
    private static final String TARGET_PKG = "com.android.launcher";

    // Instant return-to-home once home task surface appears, with fast spring fallback (~80ms)
    private static final float FAST_POS_STIFFNESS = 5600f;
    private static final float FAST_POS_DAMPING = 0.98f;
    private static final float FAST_POS_MIN_CHANGE = 18.0f;
    private static final float FAST_RADIO_MIN_CHANGE = 0.06f;
    private static final float FAST_RADIUS_STIFFNESS = 5600f;
    private static final float FAST_RADIUS_DAMPING = 1.0f;
    private static final float FAST_RADIUS_MIN_CHANGE = 16.0f;
    private static final float FAST_ALPHA_STIFFNESS = 6500f;
    private static final float FAST_ALPHA_DAMPING = 1.0f;
    private static final float FAST_ALPHA_MIN_CHANGE = 0.10f;
    private static final long INSTANT_HOME_DURATION_MS = 0L;

    private static final Set<Object> sFallbackHomeAnims =
            Collections.newSetFromMap(Collections.synchronizedMap(new WeakHashMap<>()));
    private static final Map<Object, Object> sHandlerToAnim =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, Object> sAnimToHandler =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Set<Object> sHomeAppearedHandlers =
            Collections.newSetFromMap(Collections.synchronizedMap(new WeakHashMap<>()));
    private static final Set<Object> sStartedAnims =
            Collections.newSetFromMap(Collections.synchronizedMap(new WeakHashMap<>()));

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || !TARGET_PKG.equals(lpparam.packageName)) {
            return;
        }
        final ClassLoader cl = lpparam.classLoader;
        try {
            final Class<?> fallbackSwipeHandlerCls = XposedHelpers.findClassIfExists(
                    "com.android.quickstep.FallbackSwipeHandler", cl);
            final Class<?> oplusBaseSwipeUpHandlerCls = XposedHelpers.findClassIfExists(
                    "com.oplus.quickstep.gesture.OplusBaseSwipeUpHandler", cl);
            final Class<?> fallbackHomeAnimFactoryCls = XposedHelpers.findClassIfExists(
                    "com.android.quickstep.FallbackSwipeHandler$FallbackHomeAnimationFactory", cl);
            final Class<?> customSpringAnimCls = XposedHelpers.findClassIfExists(
                    "com.android.quickstep.util.animation.CustomRectFSpringAnim", cl);
            final Class<?> oplusBaseRecentsActivityCls = XposedHelpers.findClassIfExists(
                    "com.android.quickstep.OplusBaseRecentsActivity", cl);
            final Class<?> multiTriggerPanelCls = XposedHelpers.findClassIfExists(
                    "com.oplus.quickstep.rapidreaction.widget.MultiTriggerPanelView", cl);
            final Class<?> oplusGestureStateCls = XposedHelpers.findClassIfExists(
                    "com.oplus.quickstep.gesture.OplusGestureState", cl);
            final Class<?> rapidReactionUtilsCls = XposedHelpers.findClassIfExists(
                    "com.oplus.quickstep.rapidreaction.utils.RapidReactionUtils", cl);
            final Class<?> pocketStudioLocalCls = XposedHelpers.findClassIfExists(
                    "com.android.launcher3.pocketstudio.PocketStudioLocal", cl);

            if (fallbackSwipeHandlerCls == null || oplusBaseSwipeUpHandlerCls == null) {
                log("Target Quickstep classes not found, skipping hooks.");
                return;
            }

            hookFastHomeReturn(
                    fallbackSwipeHandlerCls,
                    oplusBaseSwipeUpHandlerCls,
                    fallbackHomeAnimFactoryCls,
                    customSpringAnimCls);

            hookFloatingWindowGesture(
                    fallbackSwipeHandlerCls,
                    oplusBaseSwipeUpHandlerCls,
                    oplusBaseRecentsActivityCls,
                    multiTriggerPanelCls,
                    oplusGestureStateCls,
                    rapidReactionUtilsCls,
                    pocketStudioLocalCls);

            log("Hooks installed successfully in " + TARGET_PKG);
        } catch (Throwable t) {
            logError("Failed to install hooks", t);
        }
    }

    private void hookFastHomeReturn(
            final Class<?> fallbackSwipeHandlerCls,
            final Class<?> oplusBaseSwipeUpHandlerCls,
            final Class<?> fallbackHomeAnimFactoryCls,
            final Class<?> customSpringAnimCls) {

        if (fallbackHomeAnimFactoryCls != null) {
            XposedBridge.hookAllConstructors(fallbackHomeAnimFactoryCls, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object factory = param.thisObject;
                        Object handler = XposedHelpers.getObjectField(factory, "this$0");
                        if (handler == null || XposedHelpers.getBooleanField(handler, "mRunningOverHome")) {
                            return;
                        }
                        XposedHelpers.setLongField(factory, "mDuration", INSTANT_HOME_DURATION_MS);
                        Object homeAlpha = XposedHelpers.getObjectField(factory, "mHomeAlpha");
                        if (homeAlpha != null) {
                            XposedHelpers.setFloatField(homeAlpha, "value", 1.0f);
                        }
                    } catch (Throwable t) {
                        logError("FallbackHomeAnimationFactory.<init> hook error", t);
                    }
                }
            });

            XposedBridge.hookAllMethods(fallbackHomeAnimFactoryCls, "handleHomeTaskAppeared", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object factory = param.thisObject;
                        Object handler = XposedHelpers.getObjectField(factory, "this$0");
                        if (handler == null || XposedHelpers.getBooleanField(handler, "mRunningOverHome")) {
                            return;
                        }
                        Object homeAlpha = XposedHelpers.getObjectField(factory, "mHomeAlpha");
                        if (homeAlpha != null) {
                            XposedHelpers.setFloatField(homeAlpha, "value", 1.0f);
                        }
                    } catch (Throwable t) {
                        logError("handleHomeTaskAppeared before hook error", t);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!Boolean.TRUE.equals(param.getResult())) {
                            return;
                        }
                        Object factory = param.thisObject;
                        Object handler = XposedHelpers.getObjectField(factory, "this$0");
                        if (handler == null || XposedHelpers.getBooleanField(handler, "mRunningOverHome")) {
                            return;
                        }
                        sHomeAppearedHandlers.add(handler);
                        Object anim = sHandlerToAnim.get(handler);
                        if (anim != null && sStartedAnims.contains(anim)) {
                            XposedHelpers.callMethod(anim, "skipToEnd");
                        }
                    } catch (Throwable t) {
                        logError("handleHomeTaskAppeared after hook error", t);
                    }
                }
            });

            XposedBridge.hookAllMethods(fallbackHomeAnimFactoryCls, "playAtomicAnimation", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object factory = param.thisObject;
                        Object handler = XposedHelpers.getObjectField(factory, "this$0");
                        if (handler == null || XposedHelpers.getBooleanField(handler, "mRunningOverHome")) {
                            return;
                        }
                        Object homeAlpha = XposedHelpers.getObjectField(factory, "mHomeAlpha");
                        if (homeAlpha != null) {
                            XposedHelpers.setFloatField(homeAlpha, "value", 1.0f);
                        }
                        XposedHelpers.callMethod(factory, "updateHomeAlpha");
                        param.setResult(null);
                    } catch (Throwable t) {
                        logError("playAtomicAnimation hook error", t);
                    }
                }
            });
        }

        final Class<?> gestureStateCls = XposedHelpers.findClassIfExists(
                "com.android.quickstep.GestureState",
                fallbackSwipeHandlerCls.getClassLoader());

        XposedBridge.hookAllMethods(oplusBaseSwipeUpHandlerCls, "createAppToHomeAnimation", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    if (!fallbackSwipeHandlerCls.isInstance(param.thisObject)) {
                        return;
                    }
                    if (XposedHelpers.getBooleanField(param.thisObject, "mRunningOverHome")) {
                        return;
                    }
                    if (XposedHelpers.getBooleanField(param.thisObject, "mAppCanEnterPip")) {
                        return;
                    }
                    Object anim = param.getResult();
                    if (anim == null) {
                        return;
                    }
                    sFallbackHomeAnims.add(anim);
                    applyFastSpringFields(anim);
                    XposedHelpers.callMethod(anim, "setAsyncStart", false);

                    Object handler = param.thisObject;
                    sHandlerToAnim.put(handler, anim);
                    sAnimToHandler.put(anim, handler);

                    // Do not block HOME transition finish waiting ~400ms for invisible FallbackRecentsView page scroll
                    Object gestureState = XposedHelpers.getObjectField(param.thisObject, "mGestureState");
                    if (gestureState != null && gestureStateCls != null) {
                        int scrollingFinishedFlag = XposedHelpers.getStaticIntField(
                                gestureStateCls, "STATE_RECENTS_SCROLLING_FINISHED");
                        XposedHelpers.callMethod(gestureState, "setState", scrollingFinishedFlag);
                    }
                } catch (Throwable t) {
                    logError("createAppToHomeAnimation hook error", t);
                }
            }
        });

        if (customSpringAnimCls != null) {
            XposedBridge.hookAllMethods(customSpringAnimCls, "initAllAnimations", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object anim = param.thisObject;
                        if (!sFallbackHomeAnims.contains(anim)) {
                            return;
                        }
                        applyFastSpringFields(anim);
                        applyFastSpringRuntime(anim);
                    } catch (Throwable t) {
                        logError("CustomRectFSpringAnim.initAllAnimations hook error", t);
                    }
                }
            });

            XposedBridge.hookAllMethods(customSpringAnimCls, "start", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object anim = param.thisObject;
                        if (!sFallbackHomeAnims.contains(anim)) {
                            return;
                        }
                        sStartedAnims.add(anim);
                        Object handler = sAnimToHandler.get(anim);
                        // Only skipToEnd once the 3rd-party home task has actually appeared in WM;
                        // finishing RecentsController earlier causes WM to snap back to the closing app.
                        if (handler != null && sHomeAppearedHandlers.contains(handler)) {
                            XposedHelpers.callMethod(anim, "skipToEnd");
                        }
                    } catch (Throwable t) {
                        logError("CustomRectFSpringAnim.start hook error", t);
                    }
                }
            });
        }
    }

    private void applyFastSpringFields(Object anim) {
        XposedHelpers.setFloatField(anim, "mCenterXStiffness", FAST_POS_STIFFNESS);
        XposedHelpers.setFloatField(anim, "mCenterXDamping", FAST_POS_DAMPING);
        XposedHelpers.setFloatField(anim, "mCenterXMinimumVisibleChange", FAST_POS_MIN_CHANGE);

        XposedHelpers.setFloatField(anim, "mRectYStiffness", FAST_POS_STIFFNESS);
        XposedHelpers.setFloatField(anim, "mRectYDamping", FAST_POS_DAMPING);
        XposedHelpers.setFloatField(anim, "mRectYMinimumVisibleChange", FAST_POS_MIN_CHANGE);

        XposedHelpers.setFloatField(anim, "mWidthStiffness", FAST_POS_STIFFNESS);
        XposedHelpers.setFloatField(anim, "mWidthDamping", FAST_POS_DAMPING);
        XposedHelpers.setFloatField(anim, "mWidthMinimumVisibleChange", FAST_POS_MIN_CHANGE);

        XposedHelpers.setFloatField(anim, "mRadioStiffness", FAST_POS_STIFFNESS);
        XposedHelpers.setFloatField(anim, "mRadioDamping", FAST_POS_DAMPING);
        XposedHelpers.setFloatField(anim, "mRadioMinimumVisibleChange", FAST_RADIO_MIN_CHANGE);

        XposedHelpers.setFloatField(anim, "mRectRadiusStiffness", FAST_RADIUS_STIFFNESS);
        XposedHelpers.setFloatField(anim, "mRectRadiusDamping", FAST_RADIUS_DAMPING);
        XposedHelpers.setFloatField(anim, "mRadiusMinimumVisibleChange", FAST_RADIUS_MIN_CHANGE);

        XposedHelpers.setFloatField(anim, "mAlphaStiffness", FAST_ALPHA_STIFFNESS);
        XposedHelpers.setFloatField(anim, "mAlphaDamping", FAST_ALPHA_DAMPING);
        XposedHelpers.setFloatField(anim, "mAlphaMinimumVisibleChange", FAST_ALPHA_MIN_CHANGE);
    }

    private void applyFastSpringRuntime(Object anim) {
        tuneSpring(anim, "mCenterXSpringForce", "mCenterXSpringHolder",
                FAST_POS_STIFFNESS, FAST_POS_DAMPING, FAST_POS_MIN_CHANGE);
        tuneSpring(anim, "mRectYSpringForce", "mRectYSpringHolder",
                FAST_POS_STIFFNESS, FAST_POS_DAMPING, FAST_POS_MIN_CHANGE);
        tuneSpring(anim, "mWidthSpringForce", "mWidthSpringHolder",
                FAST_POS_STIFFNESS, FAST_POS_DAMPING, FAST_POS_MIN_CHANGE);
        tuneSpring(anim, "mRadioSpringForce", "mRadioSpringHolder",
                FAST_POS_STIFFNESS, FAST_POS_DAMPING, FAST_RADIO_MIN_CHANGE);
        tuneSpring(anim, "mRectRadiusSpringForce", "mRectRadiusSpringHolder",
                FAST_RADIUS_STIFFNESS, FAST_RADIUS_DAMPING, FAST_RADIUS_MIN_CHANGE);
        tuneSpring(anim, "mAlphaSpringForce", "mAlphaSpringHolder",
                FAST_ALPHA_STIFFNESS, FAST_ALPHA_DAMPING, FAST_ALPHA_MIN_CHANGE);
    }

    private void tuneSpring(
            Object anim,
            String forceField,
            String holderField,
            float stiffness,
            float damping,
            float minChange) {
        Object force = XposedHelpers.getObjectField(anim, forceField);
        if (force != null) {
            XposedHelpers.callMethod(force, "setStiffness", stiffness);
            XposedHelpers.callMethod(force, "setDampingRatio", damping);
        }
        Object holder = XposedHelpers.getObjectField(anim, holderField);
        if (holder != null) {
            XposedHelpers.callMethod(holder, "setMinimumVisibleChange", minChange);
        }
    }

    private void hookFloatingWindowGesture(
            final Class<?> fallbackSwipeHandlerCls,
            final Class<?> oplusBaseSwipeUpHandlerCls,
            final Class<?> oplusBaseRecentsActivityCls,
            final Class<?> multiTriggerPanelCls,
            final Class<?> oplusGestureStateCls,
            final Class<?> rapidReactionUtilsCls,
            final Class<?> pocketStudioLocalCls) {

        if (oplusBaseRecentsActivityCls != null) {
            XposedBridge.hookAllMethods(oplusBaseSwipeUpHandlerCls, "onActivityInit", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!fallbackSwipeHandlerCls.isInstance(param.thisObject)) {
                            return;
                        }
                        if (XposedHelpers.getBooleanField(param.thisObject, "mRunningOverHome")) {
                            return;
                        }
                        Object activityInterface = XposedHelpers.getObjectField(param.thisObject, "mActivityInterface");
                        Object createdActivity = activityInterface != null
                                ? XposedHelpers.callMethod(activityInterface, "getCreatedActivity")
                                : null;
                        if (createdActivity == null) {
                            createdActivity = XposedHelpers.getObjectField(param.thisObject, "mActivity");
                        }
                        if (createdActivity == null || !oplusBaseRecentsActivityCls.isInstance(createdActivity)) {
                            return;
                        }
                        Object panel = XposedHelpers.getObjectField(createdActivity, "mTriggerPanel");
                        if (panel == null) {
                            return;
                        }
                        XposedHelpers.setObjectField(param.thisObject, "triggerPanel", panel);
                        boolean isMulti = multiTriggerPanelCls != null && multiTriggerPanelCls.isInstance(panel);
                        XposedHelpers.setBooleanField(param.thisObject, "isSplitAndFloatTriggerPanel", isMulti);
                        XposedHelpers.callMethod(panel, "setSwipeUpHandler", param.thisObject);
                    } catch (Throwable t) {
                        logError("onActivityInit hook error", t);
                    }
                }
            });
        }

        XposedBridge.hookAllMethods(oplusBaseSwipeUpHandlerCls, "canSupportedRapidReaction", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    if (!fallbackSwipeHandlerCls.isInstance(param.thisObject)) {
                        return;
                    }
                    if (XposedHelpers.getBooleanField(param.thisObject, "mRunningOverHome")) {
                        param.setResult(Boolean.FALSE);
                        return;
                    }

                    Object gestureState = XposedHelpers.getObjectField(param.thisObject, "mGestureState");
                    if (gestureState == null) {
                        param.setResult(Boolean.FALSE);
                        return;
                    }

                    boolean isOplusGestureState = oplusGestureStateCls != null && oplusGestureStateCls.isInstance(gestureState);
                    if (isOplusGestureState) {
                        boolean continueLast = (Boolean) XposedHelpers.callMethod(gestureState, "getContinueLastGesture");
                        if (continueLast) {
                            param.setResult(XposedHelpers.callMethod(gestureState, "getIsSupportFloatingWindow"));
                            return;
                        }
                        XposedHelpers.callMethod(gestureState, "setSupportFloatingWindow", false);
                    }

                    Object runningTask = XposedHelpers.callMethod(gestureState, "getRunningTask");
                    ActivityManager.RunningTaskInfo topTask = runningTask != null
                            ? (ActivityManager.RunningTaskInfo) XposedHelpers.callMethod(runningTask, "getTopTask")
                            : null;
                    if (topTask == null) {
                        param.setResult(Boolean.FALSE);
                        return;
                    }

                    int displayId = XposedHelpers.getIntField(topTask, "displayId");
                    boolean defaultDisplay = (displayId == -1 || displayId == 0);
                    if (!defaultDisplay) {
                        param.setResult(Boolean.FALSE);
                        return;
                    }

                    Object inSplit = XposedHelpers.getObjectField(param.thisObject, "isInSplitScreenMode");
                    if (Boolean.TRUE.equals(inSplit)) {
                        param.setResult(Boolean.FALSE);
                        return;
                    }

                    boolean zoomSupported = true;
                    if (rapidReactionUtilsCls != null) {
                        Object instance = XposedHelpers.getStaticObjectField(rapidReactionUtilsCls, "INSTANCE");
                        if (instance != null) {
                            zoomSupported = (Boolean) XposedHelpers.callMethod(instance, "isSupportZoomWindowMode");
                        }
                        boolean singleHand = (Boolean) XposedHelpers.callStaticMethod(rapidReactionUtilsCls, "inSingleHandMode");
                        if (singleHand) {
                            zoomSupported = false;
                        }
                    }

                    boolean hasEmbedded = false;
                    if (zoomSupported && pocketStudioLocalCls != null) {
                        Intent baseIntent = topTask.baseIntent;
                        hasEmbedded = (Boolean) XposedHelpers.callStaticMethod(
                                pocketStudioLocalCls, "hasEmbeddedTask", baseIntent);
                    }

                    boolean supported = zoomSupported && !hasEmbedded;
                    if (isOplusGestureState) {
                        XposedHelpers.callMethod(gestureState, "setSupportFloatingWindow", supported);
                    }
                    param.setResult(supported);
                } catch (Throwable t) {
                    logError("canSupportedRapidReaction hook error", t);
                }
            }
        });

        XposedBridge.hookAllMethods(oplusBaseSwipeUpHandlerCls, "finishRecentsControllerToZoom", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    if (!fallbackSwipeHandlerCls.isInstance(param.thisObject)) {
                        return;
                    }
                    Object data = param.args[0];
                    Object callback = param.args[1];
                    Object inputProxy = XposedHelpers.getObjectField(param.thisObject, "mInputConsumerProxy");
                    if (inputProxy != null) {
                        XposedHelpers.callMethod(inputProxy, "destroy");
                    }
                    Object recentsView = XposedHelpers.getObjectField(param.thisObject, "mRecentsView");
                    if (recentsView != null) {
                        XposedHelpers.callMethod(recentsView, "cleanupRemoteTargets");
                    }
                    Object controller = XposedHelpers.getObjectField(param.thisObject, "mRecentsAnimationController");
                    if (controller != null) {
                        // toRecents=false avoids leaving transparent RecentsActivity over the 3rd-party launcher
                        XposedHelpers.callMethod(controller, "finishZoomController", false, callback, true, data);
                    }
                    param.setResult(null);
                } catch (Throwable t) {
                    logError("finishRecentsControllerToZoom hook error", t);
                }
            }
        });
    }

    private static void log(String msg) {
        Log.i(TAG, msg);
        XposedBridge.log(TAG + ": " + msg);
    }

    private static void logError(String msg, Throwable t) {
        Log.e(TAG, msg, t);
        XposedBridge.log(TAG + ": " + msg + " -> " + t);
    }
}
