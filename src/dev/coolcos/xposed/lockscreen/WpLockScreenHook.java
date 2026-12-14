package dev.coolcos.xposed.lockscreen;

import android.app.ActivityOptions;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.Person;
import android.app.WallpaperManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.Parcelable;
import android.provider.MediaStore;
import android.service.notification.StatusBarNotification;
import android.text.format.DateFormat;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import dev.coolcos.xposed.CoolCosPrefs;

/**
 * LSPosed hook for ColorOS 16 SystemUI (com.android.systemui) providing a Windows 10 Mobile
 * lock screen with OnePlus red hour-'1' digits, live notifications, media controls, and
 * 1:1 swipe-up curtain unlock while preserving native PIN, optical UDFPS, Face Unlock, and AOD.
 */
public final class WpLockScreenHook implements IXposedHookLoadPackage {
    private static final String TAG = "WpLockScreen";
    private static final String TARGET_PKG = "com.android.systemui";
    private static final String DISABLE_FLAG = "/data/local/tmp/wp_lock_disable";
    private static final int STATE_KEYGUARD = 1;

    private volatile Handler mMain;
    private volatile ExecutorService mBg;

    private volatile Context mAppCtx;
    private volatile FrameLayout mShadeWindowView;
    private volatile Object mStatusBarStateCtrl;
    private volatile Object mKeyguardStateCtrl;
    private volatile Object mKeyguardViewMediator;
    private volatile Object mStatusBarKeyguardViewMgr;
    private volatile Object mPrimaryBouncerInteractor;
    private volatile Object mWallpaperCtrl;
    private volatile Object mNotifPipeline;
    private volatile Object mMediaManager;
    private volatile Object mDepthCtrl;
    private volatile Object mCameraGestureHelper;
    private volatile Object mActivityStarter;
    private volatile Object mFlashlightCtrl;

    private WpLockCurtainView mCurtain;
    private final List<View> mSuppressedLockThemeViews = new ArrayList<>();
    private final List<View> mSuppressedShadeViews = new ArrayList<>();
    private boolean mCurtainShowing;
    private boolean mKeepLockThemeSuppressed;
    private boolean mKeepShadeSuppressed;
    private boolean mPreDrawRegistered;
    private boolean mReceiverRegistered;
    private int mLastWallpaperId = Integer.MIN_VALUE;
    private Bitmap mCachedWallpaper;
    private float mQsExpansion;
    private float mSeparateQsFraction;
    private float mDepthQsExpansion;
    private float mDepthFullShadeProgress;
    private float mLockShadeFraction;
    private int mAppliedBlur = -1;
    private volatile XSharedPreferences mPrefs;
    private volatile String mIconPackPkg = "";
    private volatile String mCornerAction = WpLockLogic.CORNER_CAMERA;
    private volatile IconPack mIconPack;
    private volatile int mConfigLoadGen;
    private volatile boolean mFallbackTorchOn;

    private final Runnable mSyncRunnable = new Runnable() {
        @Override
        public void run() {
            syncVisibility();
        }
    };

    private final Runnable mRestoreStockRunnable = new Runnable() {
        @Override
        public void run() {
            mKeepLockThemeSuppressed = false;
            mKeepShadeSuppressed = false;
            suppressViews(mSuppressedLockThemeViews, false, true);
            suppressViews(mSuppressedShadeViews, false, false);
        }
    };

    private final ViewTreeObserver.OnPreDrawListener mPreDrawEnforcer =
            new ViewTreeObserver.OnPreDrawListener() {
                @Override
                public boolean onPreDraw() {
                    try {
                        // Self-heal immediately if we're already unlocked onto the desktop shade.
                        if ((mKeepLockThemeSuppressed || mKeepShadeSuppressed)
                                && readStatusBarState() == 0
                                && !readBooleanField(mKeyguardStateCtrl, "mShowing", false)
                                && !readBooleanField(mKeyguardStateCtrl, "mKeyguardGoingAway", false)
                                && !readBooleanField(mKeyguardStateCtrl, "mKeyguardFadingAway", false)
                                && !readIsBouncerShowing()) {
                            mKeepLockThemeSuppressed = false;
                            mKeepShadeSuppressed = false;
                            suppressViews(mSuppressedLockThemeViews, false, true);
                            suppressViews(mSuppressedShadeViews, false, false);
                            return true;
                        }
                        if (mKeepLockThemeSuppressed) {
                            enforceHidden(mSuppressedLockThemeViews, true);
                        }
                        if (mKeepShadeSuppressed) {
                            enforceHidden(mSuppressedShadeViews, false);
                        }
                    } catch (Throwable ignored) {
                    }
                    return true;
                }
            };

    private final Runnable mRefreshNotifsRunnable = new Runnable() {
        @Override
        public void run() {
            refreshNotifications();
        }
    };

    private final Runnable mRefreshMediaRunnable = new Runnable() {
        @Override
        public void run() {
            refreshMedia();
        }
    };

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || !TARGET_PKG.equals(lpparam.packageName)) {
            return;
        }
        final ClassLoader cl = lpparam.classLoader;
        try {
            hookShadeWindowView(cl);
            hookStatusBarState(cl);
            hookKeyguardState(cl);
            hookKeyguardMediator(cl);
            hookBouncerAndQs(cl);
            hookWallpaperController(cl);
            hookNotifications(cl);
            hookMediaManager(cl);
            hookShortcutControllers(cl);
            log("Hooks installed in " + TARGET_PKG);
        } catch (Throwable t) {
            logError("Failed to install hooks", t);
        }
    }

    private Handler mainHandler() {
        Handler h = mMain;
        if (h == null) {
            Looper looper = Looper.getMainLooper();
            if (looper != null) {
                h = new Handler(looper);
                mMain = h;
            }
        }
        return h;
    }

    private ExecutorService bgExecutor() {
        ExecutorService ex = mBg;
        if (ex == null) {
            synchronized (this) {
                ex = mBg;
                if (ex == null) {
                    ex = Executors.newSingleThreadExecutor();
                    mBg = ex;
                }
            }
        }
        return ex;
    }

    private void postMain(Runnable r) {
        Handler h = mainHandler();
        if (h != null) {
            h.post(r);
        }
    }

    private void hookShadeWindowView(ClassLoader cl) {
        Class<?> cls = XposedHelpers.findClassIfExists(
                "com.android.systemui.shade.NotificationShadeWindowView", cl);
        if (cls == null) {
            log("NotificationShadeWindowView not found");
            return;
        }
        XposedBridge.hookAllMethods(cls, "onAttachedToWindow", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    FrameLayout view = (FrameLayout) param.thisObject;
                    mShadeWindowView = view;
                    mAppCtx = view.getContext().getApplicationContext();
                    postMain(new Runnable() {
                        @Override
                        public void run() {
                            ensureCurtainAttached(view);
                            syncVisibility();
                        }
                    });
                } catch (Throwable t) {
                    logError("NotificationShadeWindowView.onAttachedToWindow error", t);
                }
            }
        });

        XposedBridge.hookAllMethods(cls, "dispatchTouchEvent", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    if (!mCurtainShowing || mCurtain == null || param.args.length < 1) {
                        return;
                    }
                    MotionEvent ev = (MotionEvent) param.args[0];
                    if (ev == null) {
                        return;
                    }
                    if (mCurtain.handleWindowTouch(ev)) {
                        param.setResult(Boolean.TRUE);
                    }
                } catch (Throwable t) {
                    logError("dispatchTouchEvent hook error", t);
                }
            }
        });
    }

    private void hookStatusBarState(ClassLoader cl) {
        Class<?> cls = XposedHelpers.findClassIfExists(
                "com.android.systemui.statusbar.StatusBarStateControllerImpl", cl);
        if (cls == null) return;

        XposedBridge.hookAllConstructors(cls, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                mStatusBarStateCtrl = param.thisObject;
                scheduleSync();
            }
        });
        XC_MethodHook syncAfter = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                mStatusBarStateCtrl = param.thisObject;
                scheduleSync();
            }
        };
        XposedBridge.hookAllMethods(cls, "setState", syncAfter);
        XposedBridge.hookAllMethods(cls, "setIsDozing", syncAfter);
    }

    private void hookKeyguardState(ClassLoader cl) {
        Class<?> cls = XposedHelpers.findClassIfExists(
                "com.android.systemui.statusbar.policy.KeyguardStateControllerImpl", cl);
        if (cls == null) return;

        XposedBridge.hookAllConstructors(cls, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                mKeyguardStateCtrl = param.thisObject;
                scheduleSync();
            }
        });
        XC_MethodHook syncAfter = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                mKeyguardStateCtrl = param.thisObject;
                scheduleSync();
            }
        };
        XposedBridge.hookAllMethods(cls, "notifyKeyguardState", syncAfter);
        XposedBridge.hookAllMethods(cls, "notifyKeyguardGoingAway", syncAfter);
        XposedBridge.hookAllMethods(cls, "notifyKeyguardFadingAway", syncAfter);
        XposedBridge.hookAllMethods(cls, "notifyKeyguardDoneFading", syncAfter);
        XposedBridge.hookAllMethods(cls, "update", syncAfter);
    }

    private void hookKeyguardMediator(ClassLoader cl) {
        Class<?> cls = XposedHelpers.findClassIfExists(
                "com.android.systemui.keyguard.KeyguardViewMediator", cl);
        if (cls == null) return;

        XposedBridge.hookAllConstructors(cls, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                mKeyguardViewMediator = param.thisObject;
            }
        });
    }

    private void hookBouncerAndQs(ClassLoader cl) {
        Class<?> bouncerCls = XposedHelpers.findClassIfExists(
                "com.android.systemui.bouncer.domain.interactor.PrimaryBouncerInteractor", cl);
        if (bouncerCls != null) {
            XC_MethodHook syncAfter = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    mPrimaryBouncerInteractor = param.thisObject;
                    scheduleSync();
                }
            };
            XposedBridge.hookAllConstructors(bouncerCls, syncAfter);
            XposedBridge.hookAllMethods(bouncerCls, "show", syncAfter);
            XposedBridge.hookAllMethods(bouncerCls, "hide", syncAfter);
        }

        Class<?> sbkvmCls = XposedHelpers.findClassIfExists(
                "com.android.systemui.statusbar.phone.StatusBarKeyguardViewManager", cl);
        if (sbkvmCls != null) {
            XposedBridge.hookAllConstructors(sbkvmCls, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    mStatusBarKeyguardViewMgr = param.thisObject;
                }
            });
            XposedBridge.hookAllMethods(sbkvmCls, "setQsExpansion", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        mStatusBarKeyguardViewMgr = param.thisObject;
                        if (param.args.length > 0 && param.args[0] instanceof Float) {
                            float next = (Float) param.args[0];
                            if (Math.abs(next - mQsExpansion) > 0.005f || next == 0f || next >= 1f) {
                                mQsExpansion = next;
                                scheduleSync();
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            XC_MethodHook syncAfter = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    mStatusBarKeyguardViewMgr = param.thisObject;
                    scheduleSync();
                }
            };
            XposedBridge.hookAllMethods(sbkvmCls, "showPrimaryBouncer", syncAfter);
            XposedBridge.hookAllMethods(sbkvmCls, "hideBouncer", syncAfter);
            XposedBridge.hookAllMethods(sbkvmCls, "updateAlternateBouncerShowing", syncAfter);
        }

        Class<?> lockShadeCls = XposedHelpers.findClassIfExists(
                "com.android.systemui.statusbar.OplusLockscreenShadeTransitionControllerExImpl", cl);
        if (lockShadeCls != null) {
            XposedBridge.hookAllMethods(lockShadeCls, "setRawFraction", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args.length > 0 && param.args[0] instanceof Float) {
                            float next = (Float) param.args[0];
                            if (Math.abs(next - mLockShadeFraction) > 0.005f || next == 0f || next >= 1f) {
                                mLockShadeFraction = next;
                                scheduleSync();
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        }

        // ColorOS 16 split Control Center (QS_PANEL) expansion state
        Class<?> expMgrCls = XposedHelpers.findClassIfExists(
                "com.oplus.systemui.shade.OplusShadeExpansionStateManagerExImpl", cl);
        if (expMgrCls != null) {
            XposedBridge.hookAllMethods(expMgrCls, "onPanelExpansionChanged", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object qsState = XposedHelpers.getObjectField(param.thisObject, "qsPanelExpansionState");
                        if (qsState != null) {
                            float qf = XposedHelpers.getFloatField(qsState, "fraction");
                            if (Math.abs(qf - mSeparateQsFraction) > 0.005f || qf == 0f || qf >= 1f) {
                                mSeparateQsFraction = qf;
                                scheduleSync();
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        }

        // SurfaceFlinger frosted-blur controller tracks both Control Center and full-shade progress
        Class<?> depthCls = XposedHelpers.findClassIfExists(
                "com.android.systemui.statusbar.NotificationShadeDepthController", cl);
        if (depthCls != null) {
            XposedBridge.hookAllConstructors(depthCls, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    mDepthCtrl = param.thisObject;
                }
            });
            XposedBridge.hookAllMethods(depthCls, "setQsPanelExpansion", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        mDepthCtrl = param.thisObject;
                        if (param.args.length > 0 && param.args[0] instanceof Float) {
                            float next = (Float) param.args[0];
                            if (Math.abs(next - mDepthQsExpansion) > 0.005f || next == 0f || next >= 1f) {
                                mDepthQsExpansion = next;
                                scheduleSync();
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            XposedBridge.hookAllMethods(depthCls, "setTransitionToFullShadeProgress", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        mDepthCtrl = param.thisObject;
                        if (param.args.length > 0 && param.args[0] instanceof Float) {
                            float next = (Float) param.args[0];
                            if (Math.abs(next - mDepthFullShadeProgress) > 0.005f || next == 0f || next >= 1f) {
                                mDepthFullShadeProgress = next;
                                scheduleSync();
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            XposedBridge.hookAllMethods(depthCls, "access$onBlurApplied", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args.length >= 2 && param.args[1] instanceof Integer) {
                            mDepthCtrl = param.args[0];
                            int next = (Integer) param.args[1];
                            if (next != mAppliedBlur) {
                                mAppliedBlur = next;
                                if (readStatusBarState() != 0 || mCurtainShowing
                                        || mKeepLockThemeSuppressed || mKeepShadeSuppressed) {
                                    scheduleSync();
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        }

        Class<?> pagerCtrlCls = XposedHelpers.findClassIfExists(
                "com.oplus.systemui.separate.OplusPanelViewPagerController", cl);
        if (pagerCtrlCls != null) {
            XposedBridge.hookAllMethods(pagerCtrlCls, "transferQNSwitchForKeyguard", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args.length >= 1 && param.args[0] instanceof Float) {
                            float next = (Float) param.args[0];
                            if (param.args.length >= 2 && param.args[1] instanceof Float) {
                                next = Math.max(next, (Float) param.args[1]);
                            }
                            if (Math.abs(next - mSeparateQsFraction) > 0.005f || next == 0f || next >= 1f) {
                                mSeparateQsFraction = next;
                                scheduleSync();
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        }
    }

    private void hookWallpaperController(ClassLoader cl) {
        Class<?> cls = XposedHelpers.findClassIfExists(
                "com.oplus.systemui.keyguard.wallpaper.OplusLockScreenWallpaperController", cl);
        if (cls == null) return;

        XposedBridge.hookAllConstructors(cls, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                mWallpaperCtrl = param.thisObject;
                refreshWallpaperAsync(true);
            }
        });
        XposedBridge.hookAllMethods(cls, "access$dispatchWallpaperChangeIfNeed", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.args.length > 0 && param.args[0] != null) {
                    mWallpaperCtrl = param.args[0];
                }
                refreshWallpaperAsync(true);
            }
        });
    }

    private void hookNotifications(ClassLoader cl) {
        Class<?> pipeCls = XposedHelpers.findClassIfExists(
                "com.android.systemui.statusbar.notification.collection.NotifPipeline", cl);
        if (pipeCls != null) {
            XposedBridge.hookAllConstructors(pipeCls, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    mNotifPipeline = param.thisObject;
                }
            });
        }

        // Refresh lock screen badges whenever NotificationDataManager updates capsule data.
        Class<?> ndmCls = XposedHelpers.findClassIfExists(
                "com.oplus.systemui.keyguard.notificationcapsule.NotificationDataManager", cl);
        if (ndmCls != null) {
            XposedBridge.hookAllMethods(ndmCls, "setNotificationDataList", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    scheduleNotifRefresh();
                }
            });
        }
    }

    private void hookMediaManager(ClassLoader cl) {
        Class<?> cls = XposedHelpers.findClassIfExists(
                "com.android.systemui.media.NotificationMediaManager", cl);
        if (cls == null) return;

        XposedBridge.hookAllConstructors(cls, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                mMediaManager = param.thisObject;
            }
        });
        XC_MethodHook mediaAfter = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                mMediaManager = param.thisObject;
                scheduleMediaRefresh();
            }
        };
        XposedBridge.hookAllMethods(cls, "dispatchUpdateMediaMetaData$1", mediaAfter);
        XposedBridge.hookAllMethods(cls, "clearCurrentMediaNotificationSession", mediaAfter);
        XposedBridge.hookAllMethods(cls, "findAndUpdateMediaNotifications", mediaAfter);
    }

    private void hookShortcutControllers(ClassLoader cl) {
        Class<?> camCls = XposedHelpers.findClassIfExists(
                "com.android.systemui.camera.CameraGestureHelper", cl);
        if (camCls != null) {
            XposedBridge.hookAllConstructors(camCls, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    mCameraGestureHelper = param.thisObject;
                }
            });
        }

        Class<?> starterCls = XposedHelpers.findClassIfExists(
                "com.android.systemui.statusbar.phone.ActivityStarterImpl", cl);
        if (starterCls != null) {
            XposedBridge.hookAllConstructors(starterCls, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    mActivityStarter = param.thisObject;
                }
            });
        }

        Class<?> flashCls = XposedHelpers.findClassIfExists(
                "com.android.systemui.statusbar.policy.FlashlightControllerImpl", cl);
        if (flashCls != null) {
            XposedBridge.hookAllConstructors(flashCls, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    mFlashlightCtrl = param.thisObject;
                }
            });
            XposedBridge.hookAllMethods(flashCls, "dispatchListeners", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        mFlashlightCtrl = param.thisObject;
                        if (param.args.length >= 2
                                && Integer.valueOf(1).equals(param.args[0])
                                && param.args[1] instanceof Boolean) {
                            final boolean enabled = (Boolean) param.args[1];
                            postMain(new Runnable() {
                                @Override
                                public void run() {
                                    if (mCurtain != null) {
                                        mCurtain.setFlashlightActive(enabled);
                                    }
                                }
                            });
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        }
    }

    private void ensureCurtainAttached(FrameLayout shadeRoot) {
        if (shadeRoot == null) return;
        if (mCurtain != null && mCurtain.getParent() == shadeRoot) {
            return;
        }
        if (mCurtain != null && mCurtain.getParent() instanceof ViewGroup) {
            ((ViewGroup) mCurtain.getParent()).removeView(mCurtain);
        }
        mCurtain = new WpLockCurtainView(shadeRoot.getContext(), new WpLockCurtainView.Callbacks() {
            @Override
            public void onDismissRequested() {
                requestSystemDismiss();
            }

            @Override
            public void onCornerActionRequested() {
                handleCornerAction();
            }

            @Override
            public void onMediaAction(int action) {
                dispatchMediaAction(action);
            }
        });
        mCurtain.setVisibility(View.GONE);

        // Insert immediately BEFORE scrim_notifications / OplusPanelViewPager so pulled-down
        // Notification Shade & Control Center (and PIN bouncer / AOD) naturally draw ON TOP of
        // our WM10 curtain, eliminating any blank gap or stock flash when collapsing the shade.
        int insertIdx = findCurtainInsertIndex(shadeRoot);
        shadeRoot.addView(mCurtain, insertIdx, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        registerSystemReceivers(shadeRoot.getContext().getApplicationContext());
        if (!mPreDrawRegistered) {
            mPreDrawRegistered = true;
            shadeRoot.getViewTreeObserver().addOnPreDrawListener(mPreDrawEnforcer);
        }
        refreshWallpaperAsync(true);
        reloadConfigAsync(true);
        log("Attached WpLockCurtainView at index " + insertIdx + " / " + shadeRoot.getChildCount());
    }

    private int findCurtainInsertIndex(FrameLayout root) {
        int scrimBehindIdx = -1;
        for (int i = 0; i < root.getChildCount(); i++) {
            View child = root.getChildAt(i);
            String name = child.getClass().getName();
            String idName = "";
            try {
                if (child.getId() != View.NO_ID) {
                    idName = root.getResources().getResourceEntryName(child.getId());
                }
            } catch (Throwable ignored) {
            }
            if ("scrim_behind".equals(idName)) {
                scrimBehindIdx = i;
            }
            if ("scrim_notifications".equals(idName) || name.contains("OplusPanelViewPager")) {
                return i;
            }
        }
        if (scrimBehindIdx >= 0 && scrimBehindIdx + 1 <= root.getChildCount()) {
            return scrimBehindIdx + 1;
        }
        return 0;
    }

    private void registerSystemReceivers(Context ctx) {
        if (mReceiverRegistered || ctx == null) return;
        mReceiverRegistered = true;
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_TIME_TICK);
        filter.addAction(Intent.ACTION_TIME_CHANGED);
        filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        filter.addAction(Intent.ACTION_BATTERY_CHANGED);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        ctx.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || mCurtain == null) return;
                String act = intent.getAction();
                if (Intent.ACTION_BATTERY_CHANGED.equals(act)) {
                    int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                    int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                    int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                    int pct = (level >= 0 && scale > 0) ? Math.round(level * 100f / scale) : -1;
                    boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                            || status == BatteryManager.BATTERY_STATUS_FULL;
                    mCurtain.setBatteryAndNetwork(pct, charging, isWifiConnected(context));
                    if (mCurtainShowing) {
                        scheduleNotifRefresh();
                    }
                } else if (Intent.ACTION_SCREEN_OFF.equals(act)) {
                    mCurtain.resetCurtainImmediate();
                    scheduleSync();
                } else if (Intent.ACTION_SCREEN_ON.equals(act)) {
                    mCurtain.updateClockAndDate();
                    refreshWallpaperAsync(false);
                    reloadConfigAsync(false);
                    scheduleNotifRefresh();
                    scheduleMediaRefresh();
                    scheduleSync();
                } else {
                    mCurtain.updateClockAndDate();
                }
            }
        }, filter);

        // Live reload signal from CoolCOS UI (never trusts extras; always re-reads trusted XSharedPreferences).
        IntentFilter cfgFilter = new IntentFilter(CoolCosPrefs.ACTION_CONFIG_CHANGED);
        ctx.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                reloadConfigAsync(true);
            }
        }, cfgFilter, Context.RECEIVER_EXPORTED);

        // Keep installed-package icon map current when apps or the selected icon pack change.
        IntentFilter pkgFilter = new IntentFilter();
        pkgFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        pkgFilter.addDataScheme("package");
        ctx.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (!mIconPackPkg.isEmpty() || WpLockLogic.cornerTargetPackage(mCornerAction) != null) {
                    reloadConfigAsync(true);
                }
            }
        }, pkgFilter);
    }

    private void scheduleSync() {
        Handler h = mainHandler();
        if (h == null) return;
        h.removeCallbacks(mSyncRunnable);
        h.post(mSyncRunnable);
    }

    private void scheduleNotifRefresh() {
        Handler h = mainHandler();
        if (h == null) return;
        h.removeCallbacks(mRefreshNotifsRunnable);
        h.postDelayed(mRefreshNotifsRunnable, 60);
    }

    private void scheduleMediaRefresh() {
        Handler h = mainHandler();
        if (h == null) return;
        h.removeCallbacks(mRefreshMediaRunnable);
        h.postDelayed(mRefreshMediaRunnable, 40);
    }

    private void syncVisibility() {
        try {
            if (mShadeWindowView != null && mCurtain == null) {
                ensureCurtainAttached(mShadeWindowView);
            }
            if (mCurtain == null) return;

            boolean disabled = new File(DISABLE_FLAG).exists();
            int barState = readStatusBarState();
            boolean dozing = readIsDozing();
            boolean kgShowing = readBooleanField(mKeyguardStateCtrl, "mShowing", barState == STATE_KEYGUARD);
            boolean kgOccluded = readBooleanField(mKeyguardStateCtrl, "mOccluded", false);
            boolean kgGoingAway = readBooleanField(mKeyguardStateCtrl, "mKeyguardGoingAway", false);
            boolean kgFadingAway = readBooleanField(mKeyguardStateCtrl, "mKeyguardFadingAway", false);
            boolean kgSecure = readBooleanField(mKeyguardStateCtrl, "mSecure", false);
            boolean canDismiss = readBooleanField(mKeyguardStateCtrl, "mCanDismissLockScreen", false);
            boolean bouncerShowing = readIsBouncerShowing();
            float qsProgress = Math.max(mQsExpansion, Math.max(mDepthQsExpansion, mSeparateQsFraction));
            float notifProgress = Math.max(mLockShadeFraction,
                    Math.max(mDepthFullShadeProgress, barState == 2 ? 1f : 0f));
            int appliedBlur = mAppliedBlur >= 0 ? mAppliedBlur : readLastAppliedBlur();
            float blurProgress = (kgShowing && !bouncerShowing && appliedBlur > 2)
                    ? Math.min(1f, appliedBlur / 45f) : 0f;
            float shadeProgress = Math.max(Math.max(qsProgress, notifProgress), blurProgress);
            boolean anyShadeOpen = shadeProgress > 0.01f;
            boolean notifShadeShowing = notifProgress >= 0.12f || barState == 2;
            boolean qsOpen = qsProgress > 0.01f;
            boolean shadeLocked = barState == 2 || mLockShadeFraction > 0.01f;

            boolean shouldShow = !disabled
                    && barState == STATE_KEYGUARD
                    && kgShowing
                    && !kgOccluded
                    && !kgGoingAway
                    && !kgFadingAway
                    && !dozing
                    && !bouncerShowing
                    && !anyShadeOpen;

            boolean inKeyguardSession = kgShowing || kgGoingAway || kgFadingAway
                    || bouncerShowing || shadeLocked;
            // Pure stock lock screen theme elements (clock, bottom shortcuts, lock icon, status bar)
            // are never needed when pulling down or collapsing notifications/QS on the lock screen.
            boolean keepLockThemeSuppressed = !disabled
                    && !dozing
                    && !kgOccluded
                    && inKeyguardSession;
            // Only show NotificationStackScrollLayout on lock screen when the Notification Center
            // is actually pulled down (>=12%), never when only Control Center is open or while
            // collapsing back to the lock screen.
            boolean keepShadeSuppressed = !disabled
                    && !dozing
                    && !kgOccluded
                    && !notifShadeShowing
                    && (inKeyguardSession || (mCurtain.isDismissing() && kgShowing));

            // Smoothly fade WM10 curtain out as Control Center / Notification Center opens so
            // ColorOS frosted-glass blur behind NotificationShadeWindowView renders cleanly with
            // zero clock/Hello overlap, and smoothly fades back in during the final 22% of collapse.
            float curtainShadeAlpha = Math.max(0f, 1f - shadeProgress * 4.5f);
            boolean fadeCurtainDuringShade = !disabled
                    && !dozing
                    && !bouncerShowing
                    && !kgOccluded
                    && !kgGoingAway
                    && !kgFadingAway
                    && (kgShowing || shadeLocked)
                    && anyShadeOpen
                    && curtainShadeAlpha > 0.01f;

            Handler h = mainHandler();
            if (shouldShow) {
                if (h != null) h.removeCallbacks(mRestoreStockRunnable);
                mKeepLockThemeSuppressed = true;
                mKeepShadeSuppressed = true;
                boolean newlyShown = !mCurtainShowing;
                mCurtainShowing = true;
                if (newlyShown) {
                    mCurtain.resetCurtainImmediate();
                    mCurtain.updateClockAndDate();
                    refreshBatteryNow();
                    refreshWallpaperAsync(false);
                    refreshNotifications();
                    refreshMedia();
                    mSuppressedLockThemeViews.clear();
                    mSuppressedShadeViews.clear();
                } else if (mCurtain.getAlpha() != 1f) {
                    mCurtain.setAlpha(1f);
                }
                mCurtain.setFaceUnlockedHint(kgSecure && canDismiss);
                if (mCurtain.getVisibility() != View.VISIBLE) {
                    mCurtain.setVisibility(View.VISIBLE);
                }
                suppressViews(mSuppressedLockThemeViews, true, true);
                suppressViews(mSuppressedShadeViews, true, false);
            } else {
                // If the user just swiped the curtain up and we're transitioning straight to home,
                // let the curtain finish sliding off the top instead of snapping GONE mid-flight.
                boolean letCurtainFinishSlide = !disabled && !dozing && !bouncerShowing
                        && !qsOpen && !shadeLocked && !kgOccluded
                        && mCurtain.isDismissing() && (kgGoingAway || kgFadingAway || kgShowing);
                if (fadeCurtainDuringShade) {
                    mCurtainShowing = false;
                    if (mCurtain.getTranslationY() != 0f || mCurtain.isDismissing()) {
                        mCurtain.resetCurtainImmediate();
                    }
                    mCurtain.setAlpha(curtainShadeAlpha);
                    if (mCurtain.getVisibility() != View.VISIBLE) {
                        mCurtain.setVisibility(View.VISIBLE);
                    }
                } else if (!letCurtainFinishSlide && (mCurtainShowing || mCurtain.getVisibility() == View.VISIBLE)) {
                    mCurtainShowing = false;
                    mCurtain.setVisibility(View.GONE);
                    mCurtain.resetCurtainImmediate();
                } else if (letCurtainFinishSlide) {
                    mCurtainShowing = false;
                }

                if (keepLockThemeSuppressed) {
                    if (h != null) h.removeCallbacks(mRestoreStockRunnable);
                    mKeepLockThemeSuppressed = true;
                    mKeepShadeSuppressed = keepShadeSuppressed;
                    suppressViews(mSuppressedLockThemeViews, true, true);
                    suppressViews(mSuppressedShadeViews, keepShadeSuppressed, false);
                } else if (disabled || dozing || qsOpen || shadeLocked || kgOccluded) {
                    if (h != null) h.removeCallbacks(mRestoreStockRunnable);
                    mKeepLockThemeSuppressed = false;
                    mKeepShadeSuppressed = false;
                    suppressViews(mSuppressedLockThemeViews, false, true);
                    suppressViews(mSuppressedShadeViews, false, false);
                } else if (h != null) {
                    // Fully unlocked onto desktop: delay restoration slightly until NotificationShade
                    // finishes hiding so stock lock screen elements never flash on the last frame.
                    h.removeCallbacks(mRestoreStockRunnable);
                    h.postDelayed(mRestoreStockRunnable, 220);
                } else {
                    mKeepLockThemeSuppressed = false;
                    mKeepShadeSuppressed = false;
                    suppressViews(mSuppressedLockThemeViews, false, true);
                    suppressViews(mSuppressedShadeViews, false, false);
                }
            }
        } catch (Throwable t) {
            logError("syncVisibility error", t);
            // Fail-open: never leave the user stuck behind a broken overlay.
            try {
                mCurtainShowing = false;
                mKeepLockThemeSuppressed = false;
                mKeepShadeSuppressed = false;
                if (mCurtain != null) {
                    mCurtain.setVisibility(View.GONE);
                }
                suppressViews(mSuppressedLockThemeViews, false, true);
                suppressViews(mSuppressedShadeViews, false, false);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Suppresses or restores a tracked group of ColorOS stock views.
     * {@code lockThemeGroup=true} targets pure stock lock screen theme views (clock/shortcuts/lock icon);
     * {@code lockThemeGroup=false} targets the shared notification list container.
     */
    private void suppressViews(List<View> tracked, boolean suppress, boolean lockThemeGroup) {
        FrameLayout root = mShadeWindowView;
        if (root == null) return;
        if (suppress) {
            if (tracked.isEmpty()) {
                collectStockViews(root, tracked, lockThemeGroup);
            }
            enforceHidden(tracked, lockThemeGroup);
        } else {
            if (tracked.isEmpty()) {
                collectStockViews(root, tracked, lockThemeGroup);
            }
            for (View v : tracked) {
                if (v.getAlpha() == 0f) {
                    v.setAlpha(1f);
                }
                if (lockThemeGroup) {
                    if (v.getTranslationX() <= -9000f) {
                        v.setTranslationX(0f);
                    }
                    if (v.getTranslationY() <= -9000f) {
                        v.setTranslationY(0f);
                    }
                }
            }
            tracked.clear();
        }
    }

    private static void enforceHidden(List<View> views, boolean moveOffscreen) {
        for (int i = 0; i < views.size(); i++) {
            View v = views.get(i);
            if (v.getAlpha() != 0f) {
                v.setAlpha(0f);
            }
            if (moveOffscreen) {
                if (v.getTranslationX() != -10000f) {
                    v.setTranslationX(-10000f);
                }
                if (v.getTranslationY() != -10000f) {
                    v.setTranslationY(-10000f);
                }
            }
        }
    }

    private void collectStockViews(View view, List<View> out, boolean lockThemeGroup) {
        if (view == null || view == mCurtain) return;
        String name = view.getClass().getName();
        boolean match = lockThemeGroup
                ? (name.contains("CustomOplusKeyguardStyleClock")
                    || name.contains("OplusKeyguardBottomAreaView")
                    || name.contains("KeyguardRootView")
                    || name.contains("OplusLockIconView")
                    || name.contains("AuthKeyguardMessageArea")
                    || name.contains("LockIconTipsView")
                    || name.contains("FrontCamera")
                    || name.contains("KeyguardStatusBarView")
                    || name.contains("KeyguardNotificationCapsuleView")
                    || name.contains("KeyguardSliceView")
                    || name.contains("KeyguardIndicationArea")
                    || name.contains("KeyguardSliderLayout")
                    || name.contains("Pictorial"))
                : (name.contains("NotificationStackScrollLayout")
                    || name.contains("SharedNotificationContainer"));
        if (match) {
            out.add(view);
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectStockViews(vg.getChildAt(i), out, lockThemeGroup);
            }
        }
    }

    private void requestSystemDismiss() {
        try {
            if (mKeyguardViewMediator != null) {
                for (java.lang.reflect.Method m : mKeyguardViewMediator.getClass().getMethods()) {
                    if ("dismiss".equals(m.getName()) && m.getParameterTypes().length == 2) {
                        m.invoke(mKeyguardViewMediator, new Object[]{null, null});
                        return;
                    }
                }
            }
        } catch (Throwable t) {
            logError("KeyguardViewMediator.dismiss error", t);
        }
        try {
            if (mStatusBarKeyguardViewMgr != null) {
                XposedHelpers.callMethod(mStatusBarKeyguardViewMgr, "showPrimaryBouncer", "wp_swipe", true);
            }
        } catch (Throwable t) {
            logError("showPrimaryBouncer fallback error", t);
        }
    }

    private void handleCornerAction() {
        String action = WpLockLogic.normalizeCornerAction(mCornerAction);
        log("Corner shortcut tapped: " + action);
        if (WpLockLogic.CORNER_NONE.equals(action)) {
            return;
        }
        if (WpLockLogic.CORNER_FLASHLIGHT.equals(action)) {
            toggleFlashlight();
            return;
        }
        String targetPkg = WpLockLogic.cornerTargetPackage(action);
        if (targetPkg != null) {
            launchCustomApp(targetPkg);
            return;
        }
        launchSecureCamera();
    }

    private void toggleFlashlight() {
        try {
            if (mFlashlightCtrl != null) {
                Object cur = XposedHelpers.callMethod(mFlashlightCtrl, "isEnabled");
                boolean next = !Boolean.TRUE.equals(cur);
                XposedHelpers.callMethod(mFlashlightCtrl, "setFlashlight", next);
                if (mCurtain != null) {
                    mCurtain.setFlashlightActive(next);
                }
                return;
            }
        } catch (Throwable t) {
            logError("FlashlightController toggle error", t);
        }
        Context ctx = mAppCtx;
        if (ctx == null) return;
        try {
            CameraManager cm = ctx.getSystemService(CameraManager.class);
            if (cm == null) return;
            for (String id : cm.getCameraIdList()) {
                CameraCharacteristics cc = cm.getCameraCharacteristics(id);
                Boolean hasFlash = cc.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                Integer facing = cc.get(CameraCharacteristics.LENS_FACING);
                if (Boolean.TRUE.equals(hasFlash)
                        && (facing == null || facing == CameraCharacteristics.LENS_FACING_BACK)) {
                    boolean next = !mFallbackTorchOn;
                    cm.setTorchMode(id, next);
                    mFallbackTorchOn = next;
                    if (mCurtain != null) {
                        mCurtain.setFlashlightActive(next);
                    }
                    return;
                }
            }
        } catch (Throwable t) {
            logError("CameraManager torch fallback error", t);
        }
    }

    private void launchCustomApp(String pkg) {
        Context ctx = mAppCtx;
        if (ctx == null || pkg == null || pkg.isEmpty()) return;
        try {
            Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
            if (launch == null) {
                log("No launch intent for custom corner app: " + pkg);
                return;
            }
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            if (mActivityStarter != null) {
                XposedHelpers.callMethod(mActivityStarter, "postStartActivityDismissingKeyguard", launch, 0);
                return;
            }
            requestSystemDismiss();
            ctx.startActivity(launch);
        } catch (Throwable t) {
            logError("launchCustomApp error for " + pkg, t);
        }
    }

    private void launchSecureCamera() {
        Context ctx = mAppCtx;
        if (ctx == null) return;
        try {
            boolean kgSecure = readBooleanField(mKeyguardStateCtrl, "mSecure", false);
            boolean canDismiss = readBooleanField(mKeyguardStateCtrl, "mCanDismissLockScreen", false);
            ComponentName cam = IconPack.resolveCameraComponent(ctx.getPackageManager());

            // Explicit component avoids ResolverActivity hijacks (e.g. AppManager ActivityInterceptor)
            // that cannot draw over a locked keyguard.
            Intent intent = new Intent((kgSecure && !canDismiss)
                    ? MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE
                    : MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA);
            if (cam != null) {
                intent.setComponent(cam);
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);

            if (kgSecure && !canDismiss) {
                if (startActivityViaAtm(ctx, intent)) {
                    return;
                }
                ctx.startActivity(intent, ActivityOptions.makeBasic().toBundle());
                return;
            }

            if (mActivityStarter != null) {
                XposedHelpers.callMethod(mActivityStarter, "postStartActivityDismissingKeyguard", intent, 0);
                return;
            }
            ctx.startActivity(intent);
        } catch (Throwable t) {
            logError("launchSecureCamera error", t);
            try {
                if (mCameraGestureHelper != null) {
                    XposedHelpers.callMethod(mCameraGestureHelper, "launchCamera", 0);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private boolean startActivityViaAtm(Context ctx, Intent intent) {
        Object helper = mCameraGestureHelper;
        if (helper == null) return false;
        try {
            Object atm = XposedHelpers.getObjectField(helper, "activityTaskManager");
            Object userInteractor = XposedHelpers.getObjectField(helper, "selectedUserInteractor");
            if (atm == null || userInteractor == null) return false;
            int userId = (Integer) XposedHelpers.callMethod(userInteractor, "getSelectedUserId");
            String basePkg = (String) XposedHelpers.callMethod(ctx, "getBasePackageName");
            String attrTag = ctx.getAttributionTag();
            String resolvedType = intent.resolveTypeIfNeeded(ctx.getContentResolver());
            ActivityOptions opts = ActivityOptions.makeBasic();
            try {
                XposedHelpers.callMethod(opts, "setDisallowEnterPictureInPictureWhileLaunching", true);
                XposedHelpers.callMethod(opts, "setRotationAnimationHint", 3);
            } catch (Throwable ignored) {
            }
            for (java.lang.reflect.Method m : atm.getClass().getMethods()) {
                if ("startActivityAsUser".equals(m.getName()) && m.getParameterTypes().length == 12) {
                    m.invoke(atm,
                            null, basePkg, attrTag, intent, resolvedType,
                            null, null, 0, Intent.FLAG_ACTIVITY_NEW_TASK,
                            null, opts.toBundle(), userId);
                    return true;
                }
            }
        } catch (Throwable t) {
            logError("startActivityViaAtm fallback", t);
        }
        return false;
    }

    private boolean readFlashlightEnabled() {
        try {
            if (mFlashlightCtrl != null) {
                return Boolean.TRUE.equals(XposedHelpers.callMethod(mFlashlightCtrl, "isEnabled"));
            }
        } catch (Throwable ignored) {
        }
        return mFallbackTorchOn;
    }

    private void dispatchMediaAction(int action) {
        MediaController mc = resolveActiveMediaController();
        if (mc == null) return;
        try {
            MediaController.TransportControls tc = mc.getTransportControls();
            if (action == WpLockCurtainView.MEDIA_PREV) {
                tc.skipToPrevious();
            } else if (action == WpLockCurtainView.MEDIA_NEXT) {
                tc.skipToNext();
            } else if (action == WpLockCurtainView.MEDIA_PLAY_PAUSE) {
                PlaybackState ps = mc.getPlaybackState();
                int st = ps != null ? ps.getState() : PlaybackState.STATE_NONE;
                if (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING) {
                    tc.pause();
                } else {
                    tc.play();
                }
            }
            scheduleMediaRefresh();
        } catch (Throwable t) {
            logError("dispatchMediaAction error", t);
        }
    }

    private void refreshWallpaperAsync(final boolean force) {
        final Context ctx = mAppCtx;
        if (ctx == null || mCurtain == null) return;
        bgExecutor().execute(new Runnable() {
            @Override
            public void run() {
                try {
                    WallpaperManager wm = WallpaperManager.getInstance(ctx);
                    int lockId = wm.getWallpaperId(WallpaperManager.FLAG_LOCK);
                    if (lockId < 0) {
                        lockId = wm.getWallpaperId(WallpaperManager.FLAG_SYSTEM);
                    }
                    if (!force && lockId == mLastWallpaperId && mCachedWallpaper != null
                            && !mCachedWallpaper.isRecycled()) {
                        return;
                    }
                    Bitmap bmp = loadLockWallpaperBitmap(ctx, wm);
                    if (bmp != null && !bmp.isRecycled()) {
                        mLastWallpaperId = lockId;
                        final Bitmap old = mCachedWallpaper;
                        mCachedWallpaper = bmp;
                        postMain(new Runnable() {
                            @Override
                            public void run() {
                                if (mCurtain != null) {
                                    mCurtain.setWallpaperBitmap(bmp);
                                }
                                if (old != null && old != bmp && !old.isRecycled()) {
                                    old.recycle();
                                }
                            }
                        });
                    } else if (mWallpaperCtrl != null) {
                        final Drawable d = (Drawable) XposedHelpers.callMethod(mWallpaperCtrl, "getDrawable");
                        if (d != null) {
                            mLastWallpaperId = lockId;
                            postMain(new Runnable() {
                                @Override
                                public void run() {
                                    if (mCurtain != null) {
                                        mCurtain.setWallpaperDrawable(d);
                                    }
                                }
                            });
                        }
                    }
                } catch (Throwable t) {
                    logError("refreshWallpaperAsync error", t);
                }
            }
        });
    }

    private Bitmap loadLockWallpaperBitmap(Context ctx, WallpaperManager wm) {
        // 1. Prefer ColorOS's own lock screen wallpaper controller copy (matches Omalauncher lock sync).
        if (mWallpaperCtrl != null) {
            try {
                Object res = XposedHelpers.callMethod(mWallpaperCtrl, "copyWallpaperBitmap");
                if (res instanceof Bitmap && !((Bitmap) res).isRecycled()) {
                    return (Bitmap) res;
                }
            } catch (Throwable ignored) {
            }
        }
        // 2. Fallback: WallpaperManager lock/system file descriptor decoded to screen bounds.
        int[] flags = new int[]{WallpaperManager.FLAG_LOCK, WallpaperManager.FLAG_SYSTEM};
        int reqW = ctx.getResources().getDisplayMetrics().widthPixels;
        int reqH = ctx.getResources().getDisplayMetrics().heightPixels;
        for (int flag : flags) {
            try (ParcelFileDescriptor pfd = wm.getWallpaperFile(flag)) {
                if (pfd != null) {
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inJustDecodeBounds = true;
                    BitmapFactory.decodeFileDescriptor(pfd.getFileDescriptor(), null, opts);
                    int sample = 1;
                    while (opts.outWidth / (sample * 2) >= reqW && opts.outHeight / (sample * 2) >= reqH) {
                        sample *= 2;
                    }
                    BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
                    decodeOpts.inSampleSize = sample;
                    decodeOpts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                    Bitmap bmp = BitmapFactory.decodeFileDescriptor(pfd.getFileDescriptor(), null, decodeOpts);
                    if (bmp != null) {
                        return bmp;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private void refreshNotifications() {
        if (mCurtain == null || mAppCtx == null) return;
        try {
            List<WpLockLogic.RawNotif> list = new ArrayList<>();
            IconPack pack = mIconPack;
            Map<String, Drawable> packCache = pack != null ? new HashMap<String, Drawable>() : null;
            int densityDpi = mAppCtx.getResources().getDisplayMetrics().densityDpi;
            if (mNotifPipeline != null) {
                Object all = XposedHelpers.callMethod(mNotifPipeline, "getAllNotifs");
                if (all instanceof Collection<?>) {
                    for (Object entry : (Collection<?>) all) {
                        if (entry == null) continue;
                        StatusBarNotification sbn = (StatusBarNotification) XposedHelpers.callMethod(entry, "getSbn");
                        if (sbn == null) continue;
                        Notification n = sbn.getNotification();
                        if (n == null) continue;
                        boolean ongoing = (n.flags & Notification.FLAG_ONGOING_EVENT) != 0
                                || (n.flags & Notification.FLAG_FOREGROUND_SERVICE) != 0;
                        boolean groupSummary = (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0;
                        Bundle extras = n.extras;
                        String title = safeExtraString(extras, Notification.EXTRA_TITLE);
                        String bigTitle = safeExtraString(extras, Notification.EXTRA_TITLE_BIG);
                        String subText = safeExtraString(extras, Notification.EXTRA_SUB_TEXT);
                        String summaryText = safeExtraString(extras, Notification.EXTRA_SUMMARY_TEXT);
                        String bigText = safeExtraString(extras, Notification.EXTRA_BIG_TEXT);
                        String text = safeExtraString(extras, Notification.EXTRA_TEXT);
                        if (text.isEmpty()) {
                            text = bigText;
                        }
                        int structuredCount = Math.max(
                                readMessagingMessageCount(extras),
                                readInboxLineCount(extras));
                        int msgCount = WpLockLogic.extractNotificationCount(
                                n.number,
                                title,
                                text,
                                new String[]{bigTitle, subText, summaryText},
                                bigText.equals(text) ? "" : bigText,
                                structuredCount);
                        String pkg = sbn.getPackageName();
                        Drawable iconDrawable = null;
                        boolean fromIconPack = false;
                        if (pack != null && !ongoing && !groupSummary
                                && !WpLockLogic.isIgnoredQuickStatusPkg(pkg)) {
                            if (packCache.containsKey(pkg)) {
                                iconDrawable = packCache.get(pkg);
                            } else {
                                iconDrawable = pack.loadForPackage(mAppCtx, pkg, densityDpi);
                                packCache.put(pkg, iconDrawable);
                            }
                            if (iconDrawable != null) {
                                fromIconPack = true;
                            }
                        }
                        if (iconDrawable == null) {
                            try {
                                Icon smallIcon = n.getSmallIcon();
                                if (smallIcon != null) {
                                    iconDrawable = smallIcon.loadDrawable(mAppCtx);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                        list.add(new WpLockLogic.RawNotif(
                                pkg,
                                title,
                                text,
                                sbn.getPostTime(),
                                msgCount,
                                ongoing,
                                groupSummary,
                                iconDrawable,
                                fromIconPack));
                    }
                }
            }
            mCurtain.setNotifications(list, readNextAlarmText(mAppCtx));
        } catch (Throwable t) {
            logError("refreshNotifications error", t);
        }
    }

    private String[] readConfiguredPrefs() {
        try {
            XSharedPreferences prefs = mPrefs;
            if (prefs == null || prefs.getFile() == null || !prefs.getFile().canRead()) {
                prefs = new XSharedPreferences(CoolCosPrefs.MODULE_PKG, CoolCosPrefs.PREFS_NAME);
                mPrefs = prefs;
            }
            prefs.reload();
            String pkg = prefs.getString(CoolCosPrefs.KEY_LOCK_ICON_PACK, "");
            String corner = prefs.getString(CoolCosPrefs.KEY_LOCK_CORNER_ACTION, WpLockLogic.CORNER_CAMERA);
            return new String[]{
                    pkg == null ? "" : pkg.trim(),
                    WpLockLogic.normalizeCornerAction(corner)
            };
        } catch (Throwable t) {
            logError("readConfiguredPrefs error", t);
            return new String[]{"", WpLockLogic.CORNER_CAMERA};
        }
    }

    private void reloadConfigAsync(final boolean force) {
        final Context ctx = mAppCtx;
        if (ctx == null) return;
        final int gen = ++mConfigLoadGen;
        bgExecutor().execute(new Runnable() {
            @Override
            public void run() {
                try {
                    String[] cfg = readConfiguredPrefs();
                    String desiredPack = cfg[0];
                    String desiredCorner = cfg[1];
                    boolean packChanged = !desiredPack.equals(mIconPackPkg)
                            || (!desiredPack.isEmpty() && mIconPack == null);
                    boolean cornerChanged = !desiredCorner.equals(mCornerAction);
                    if (!force && !packChanged && !cornerChanged) {
                        return;
                    }
                    IconPack loaded = packChanged
                            ? (desiredPack.isEmpty() ? null : IconPack.load(ctx, desiredPack))
                            : mIconPack;
                    if (gen != mConfigLoadGen) {
                        return;
                    }
                    mIconPackPkg = desiredPack;
                    mCornerAction = desiredCorner;
                    mIconPack = loaded;

                    int dpi = ctx.getResources().getDisplayMetrics().densityDpi;
                    final int cornerMode;
                    final Drawable cornerIcon;
                    final boolean cornerFromPack;
                    final boolean flashOn = readFlashlightEnabled();

                    if (WpLockLogic.CORNER_NONE.equals(desiredCorner)) {
                        cornerMode = WpLockCurtainView.CORNER_MODE_NONE;
                        cornerIcon = null;
                        cornerFromPack = false;
                    } else if (WpLockLogic.CORNER_FLASHLIGHT.equals(desiredCorner)) {
                        cornerMode = WpLockCurtainView.CORNER_MODE_FLASHLIGHT;
                        cornerIcon = null;
                        cornerFromPack = false;
                    } else {
                        String targetPkg = WpLockLogic.cornerTargetPackage(desiredCorner);
                        if (targetPkg != null) {
                            cornerMode = WpLockCurtainView.CORNER_MODE_APP;
                            Drawable packDrawable = loaded != null
                                    ? loaded.loadForPackage(ctx, targetPkg, dpi) : null;
                            if (packDrawable != null) {
                                cornerIcon = packDrawable;
                                cornerFromPack = true;
                            } else {
                                Drawable appFallback = null;
                                try {
                                    appFallback = ctx.getPackageManager().getApplicationIcon(targetPkg);
                                } catch (Throwable ignored) {
                                }
                                cornerIcon = appFallback;
                                cornerFromPack = false;
                            }
                        } else {
                            cornerMode = WpLockCurtainView.CORNER_MODE_CAMERA;
                            cornerIcon = loaded != null ? loaded.loadForCamera(ctx, dpi) : null;
                            cornerFromPack = (cornerIcon != null);
                        }
                    }

                    log("Config active: pack=" + (loaded != null
                            ? loaded.getPackageName() + " (" + loaded.getMappedCount() + " entries)"
                            : "system-default") + ", corner=" + desiredCorner);
                    postMain(new Runnable() {
                        @Override
                        public void run() {
                            if (mCurtain != null) {
                                mCurtain.setCornerShortcut(cornerMode, cornerIcon, cornerFromPack, flashOn);
                            }
                            refreshNotifications();
                        }
                    });
                } catch (Throwable t) {
                    logError("reloadConfigAsync error", t);
                }
            }
        });
    }

    private void refreshMedia() {
        if (mCurtain == null) return;
        try {
            MediaController mc = resolveActiveMediaController();
            if (mc == null) {
                mCurtain.setMediaState(false, null, null, null, false);
                return;
            }
            PlaybackState ps = mc.getPlaybackState();
            int state = ps != null ? ps.getState() : PlaybackState.STATE_NONE;
            boolean playing = state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING;
            boolean active = playing || state == PlaybackState.STATE_PAUSED;
            if (!active) {
                mCurtain.setMediaState(false, null, null, null, false);
                return;
            }
            MediaMetadata meta = mc.getMetadata();
            if (meta == null && mMediaManager != null) {
                meta = (MediaMetadata) XposedHelpers.callMethod(mMediaManager, "getMediaMetadata");
            }
            if (meta == null) {
                mCurtain.setMediaState(false, null, null, null, false);
                return;
            }
            String title = meta.getString(MediaMetadata.METADATA_KEY_TITLE);
            if (title == null) title = meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
            String artist = meta.getString(MediaMetadata.METADATA_KEY_ARTIST);
            if (artist == null) artist = meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
            Bitmap art = meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (art == null) art = meta.getBitmap(MediaMetadata.METADATA_KEY_ART);
            mCurtain.setMediaState(true, title, artist, art, playing);
        } catch (Throwable t) {
            logError("refreshMedia error", t);
        }
    }

    private MediaController resolveActiveMediaController() {
        try {
            if (mMediaManager != null) {
                Object mc = XposedHelpers.getObjectField(mMediaManager, "mMediaController");
                if (mc instanceof MediaController) {
                    PlaybackState ps = ((MediaController) mc).getPlaybackState();
                    if (ps != null && (ps.getState() == PlaybackState.STATE_PLAYING
                            || ps.getState() == PlaybackState.STATE_PAUSED
                            || ps.getState() == PlaybackState.STATE_BUFFERING)) {
                        return (MediaController) mc;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        // Fallback: query MediaSessionManager directly (SystemUI holds MEDIA_CONTENT_CONTROL).
        try {
            if (mAppCtx != null) {
                MediaSessionManager msm = mAppCtx.getSystemService(MediaSessionManager.class);
                if (msm != null) {
                    List<MediaController> controllers = msm.getActiveSessions(null);
                    MediaController pausedFallback = null;
                    for (MediaController c : controllers) {
                        PlaybackState ps = c.getPlaybackState();
                        if (ps == null) continue;
                        if (ps.getState() == PlaybackState.STATE_PLAYING
                                || ps.getState() == PlaybackState.STATE_BUFFERING) {
                            return c;
                        }
                        if (pausedFallback == null && ps.getState() == PlaybackState.STATE_PAUSED) {
                            pausedFallback = c;
                        }
                    }
                    return pausedFallback;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private void refreshBatteryNow() {
        Context ctx = mAppCtx;
        if (ctx == null || mCurtain == null) return;
        try {
            Intent sticky = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (sticky != null) {
                int level = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                int status = sticky.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                int pct = (level >= 0 && scale > 0) ? Math.round(level * 100f / scale) : -1;
                boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                        || status == BatteryManager.BATTERY_STATUS_FULL;
                mCurtain.setBatteryAndNetwork(pct, charging, isWifiConnected(ctx));
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean isWifiConnected(Context ctx) {
        try {
            ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
            if (cm == null) return false;
            Network net = cm.getActiveNetwork();
            if (net == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(net);
            return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private String readNextAlarmText(Context ctx) {
        try {
            AlarmManager am = ctx.getSystemService(AlarmManager.class);
            if (am == null) return null;
            AlarmManager.AlarmClockInfo info = am.getNextAlarmClock();
            if (info == null || info.getTriggerTime() <= 0) return null;
            Date trigger = new Date(info.getTriggerTime());
            boolean is24h = DateFormat.is24HourFormat(ctx);
            return DateFormat.format(is24h ? "EEE HH:mm" : "EEE h:mm a", trigger).toString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private int readStatusBarState() {
        try {
            if (mStatusBarStateCtrl != null) {
                return XposedHelpers.getIntField(mStatusBarStateCtrl, "mState");
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private boolean readIsDozing() {
        try {
            if (mStatusBarStateCtrl != null) {
                return XposedHelpers.getBooleanField(mStatusBarStateCtrl, "mIsDozing");
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private int readLastAppliedBlur() {
        try {
            if (mDepthCtrl != null) {
                return XposedHelpers.getIntField(mDepthCtrl, "lastAppliedBlur");
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private boolean readIsBouncerShowing() {
        try {
            if (mPrimaryBouncerInteractor != null) {
                Object res = XposedHelpers.callMethod(mPrimaryBouncerInteractor, "isBouncerShowing");
                if (Boolean.TRUE.equals(res)) return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (mStatusBarKeyguardViewMgr != null) {
                Object res = XposedHelpers.callMethod(mStatusBarKeyguardViewMgr, "isBouncerShowing");
                if (Boolean.TRUE.equals(res)) return true;
            }
        } catch (Throwable ignored) {
        }
        return readBooleanField(mKeyguardStateCtrl, "mPrimaryBouncerShowing", false);
    }

    private static boolean readBooleanField(Object obj, String field, boolean fallback) {
        if (obj == null) return fallback;
        try {
            return XposedHelpers.getBooleanField(obj, field);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static String safeExtraString(Bundle extras, String key) {
        if (extras == null) return "";
        try {
            return charSeqStr(extras.getCharSequence(key)).trim();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static int readInboxLineCount(Bundle extras) {
        if (extras == null) return 0;
        try {
            CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
            if (lines == null) return 0;
            int count = 0;
            for (CharSequence line : lines) {
                if (line != null && !line.toString().trim().isEmpty()) {
                    count++;
                }
            }
            return count;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static int readMessagingMessageCount(Bundle extras) {
        if (extras == null) return 0;
        try {
            Parcelable[] raw = extras.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable.class);
            if (raw == null || raw.length == 0) return 0;
            List<Notification.MessagingStyle.Message> msgs =
                    Notification.MessagingStyle.Message.getMessagesFromBundleArray(raw);
            if (msgs == null || msgs.size() <= 1) {
                return msgs != null ? msgs.size() : 0;
            }
            Person self = extras.getParcelable(Notification.EXTRA_MESSAGING_PERSON, Person.class);
            int incoming = 0;
            for (int i = 0; i < msgs.size(); i++) {
                Person sender = msgs.get(i).getSenderPerson();
                if (sender != null && (self == null || !samePerson(sender, self))) {
                    incoming++;
                }
            }
            return incoming > 0 ? incoming : msgs.size();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static boolean samePerson(Person a, Person b) {
        String ak = a.getKey();
        String bk = b.getKey();
        if (ak != null && !ak.isEmpty() && bk != null && !bk.isEmpty()) {
            return ak.equals(bk);
        }
        if (a.getUri() != null && a.getUri().equals(b.getUri())) {
            return true;
        }
        return a.getName() != null && b.getName() != null
                && a.getName().toString().equals(b.getName().toString());
    }

    private static String charSeqStr(CharSequence cs) {
        return cs == null ? "" : cs.toString();
    }

    private static void log(String msg) {
        Log.i(TAG, msg);
        XposedBridge.log(TAG + ": " + msg);
    }

    private static void logError(String msg, Throwable t) {
        Log.e(TAG, msg, t);
        XposedBridge.log(TAG + ": " + msg);
        XposedBridge.log(t);
    }
}
