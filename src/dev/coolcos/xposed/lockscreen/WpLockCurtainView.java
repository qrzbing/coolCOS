package dev.coolcos.xposed.lockscreen;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.fonts.FontVariationAxis;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Windows 10 Mobile lock screen curtain view with OnePlus red hour-'1' accent.
 * Designed to live inside ColorOS 16 NotificationShadeWindowView without overlapping
 * the OnePlus 12 optical under-display fingerprint sensor (~204dp from bottom).
 */
final class WpLockCurtainView extends FrameLayout {

    interface Callbacks {
        void onDismissRequested();
        void onCornerActionRequested();
        void onMediaAction(int action);
    }

    static final int MEDIA_PREV = 1;
    static final int MEDIA_PLAY_PAUSE = 2;
    static final int MEDIA_NEXT = 3;

    static final int CORNER_MODE_NONE = 0;
    static final int CORNER_MODE_CAMERA = 1;
    static final int CORNER_MODE_FLASHLIGHT = 2;
    static final int CORNER_MODE_APP = 3;

    // OnePlus 12 optical UDFPS calibration (measured via OnScreenFingerprintUiMech dump).
    private static final float UDFPS_CENTER_MARGIN_BOTTOM_DP = 204f;
    private static final float UDFPS_SAFE_RADIUS_DP = 36f;

    private final Callbacks mCallbacks;
    private final float mDensity;
    private final int mTouchSlop;

    private final Typeface mClockTypeface;
    private final Typeface mLightTypeface;
    private final Typeface mRegularTypeface;

    private final ImageView mWallpaperView;
    private final StatusStripView mStatusStripView;
    private final LinearLayout mMediaBar;
    private final ImageView mMediaArtView;
    private final TextView mMediaTitleView;
    private final TextView mMediaArtistView;
    private final WireGlyphView mMediaPrevBtn;
    private final WireGlyphView mMediaPlayPauseBtn;
    private final WireGlyphView mMediaNextBtn;
    private final TextView mHelloView;

    private final TextView mClockView;
    private final TextView mDateView;
    private final TextView mDetailLine1View;
    private final TextView mDetailLine2View;
    private final LinearLayout mQuickStatusRow;
    private final FrameLayout mCameraBtn;
    private final WireGlyphView mCameraGlyph;
    private final ImageView mCameraIconView;

    private boolean mTracking;
    private boolean mDragging;
    private boolean mDismissing;
    private int mPressedControl; // 0=none, 1=prev, 2=play/pause, 3=next, 4=camera
    private float mDownRawX;
    private float mDownRawY;
    private VelocityTracker mVelocityTracker;
    private Animator mActiveAnim;

    private int mBatteryPct = -1;
    private boolean mCharging;
    private boolean mWifiConnected;
    private boolean mFaceUnlocked;
    private int mCornerMode = CORNER_MODE_CAMERA;
    private boolean mFlashlightOn;

    WpLockCurtainView(Context context, Callbacks callbacks) {
        super(context);
        mCallbacks = callbacks;
        mDensity = context.getResources().getDisplayMetrics().density;
        mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();

        mClockTypeface = buildVariableTypeface(200, "sans-serif-thin");
        mLightTypeface = buildVariableTypeface(300, "sans-serif-light");
        mRegularTypeface = buildVariableTypeface(450, "sans-serif");

        setBackgroundColor(Color.TRANSPARENT);
        setClickable(false);

        // 1. Full-bleed lock screen wallpaper (hidden at rest so ColorOS SurfaceFlinger blur behind
        // NotificationShadeWindowView renders natively for Control Center / Notification Center;
        // shown seamlessly during upward curtain drag / bounce so the wallpaper lifts with the clock).
        mWallpaperView = new ImageView(context);
        mWallpaperView.setBackgroundColor(Color.BLACK);
        mWallpaperView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        mWallpaperView.setVisibility(View.INVISIBLE);
        addView(mWallpaperView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // 2. Subtle WM10 bottom & top contrast gradient scrims
        View bottomScrim = new View(context);
        GradientDrawable scrimBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x00000000, 0x3A000000, 0x9E000000});
        bottomScrim.setBackground(scrimBg);
        LayoutParams scrimLp = new LayoutParams(LayoutParams.MATCH_PARENT, dp(310));
        scrimLp.gravity = Gravity.BOTTOM;
        addView(bottomScrim, scrimLp);

        View topScrim = new View(context);
        GradientDrawable topScrimBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x48000000, 0x00000000});
        topScrim.setBackground(topScrimBg);
        LayoutParams topScrimLp = new LayoutParams(LayoutParams.MATCH_PARENT, dp(72));
        topScrimLp.gravity = Gravity.TOP;
        addView(topScrim, topScrimLp);

        // 3. WM10 top container: seamless full-bleed top media bar + Windows Hello prompt
        // Placed under mStatusStripView so the media backdrop extends cleanly to y = 0 behind status icons.
        LinearLayout topStack = new LinearLayout(context);
        topStack.setOrientation(LinearLayout.VERTICAL);
        LayoutParams topStackLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        topStackLp.gravity = Gravity.TOP;
        addView(topStack, topStackLp);

        mMediaBar = new LinearLayout(context);
        mMediaBar.setOrientation(LinearLayout.HORIZONTAL);
        mMediaBar.setGravity(Gravity.CENTER_VERTICAL);
        mMediaBar.setPadding(dp(18), dp(48), dp(12), dp(12));
        GradientDrawable mediaBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xA8000000, 0x8A000000, 0x66000000});
        mMediaBar.setBackground(mediaBg);
        mMediaBar.setVisibility(View.GONE);

        mMediaArtView = new ImageView(context);
        mMediaArtView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        LinearLayout.LayoutParams artLp = new LinearLayout.LayoutParams(dp(42), dp(42));
        artLp.rightMargin = dp(12);
        mMediaBar.addView(mMediaArtView, artLp);

        LinearLayout mediaTextCol = new LinearLayout(context);
        mediaTextCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams textColLp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        textColLp.rightMargin = dp(8);

        mMediaTitleView = makeText(context, 14f, mRegularTypeface, 0xF5FFFFFF, true);
        mMediaArtistView = makeText(context, 12f, mLightTypeface, 0xC8FFFFFF, true);
        mediaTextCol.addView(mMediaTitleView);
        mediaTextCol.addView(mMediaArtistView);
        mMediaBar.addView(mediaTextCol, textColLp);

        mMediaPrevBtn = new WireGlyphView(context, WireGlyphView.GLYPH_PREV);
        mMediaPlayPauseBtn = new WireGlyphView(context, WireGlyphView.GLYPH_PAUSE);
        mMediaNextBtn = new WireGlyphView(context, WireGlyphView.GLYPH_NEXT);
        mMediaBar.addView(mMediaPrevBtn, new LinearLayout.LayoutParams(dp(38), dp(38)));
        mMediaBar.addView(mMediaPlayPauseBtn, new LinearLayout.LayoutParams(dp(40), dp(38)));
        mMediaBar.addView(mMediaNextBtn, new LinearLayout.LayoutParams(dp(38), dp(38)));
        topStack.addView(mMediaBar, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        mHelloView = makeText(context, 13f, mLightTypeface, 0xE8FFFFFF, true);
        mHelloView.setGravity(Gravity.CENTER_HORIZONTAL);
        mHelloView.setShadowLayer(dp(2), 0f, dp(1), 0x80000000);
        LinearLayout.LayoutParams helloLp = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        helloLp.topMargin = dp(54);
        mHelloView.setVisibility(View.GONE);
        topStack.addView(mHelloView, helloLp);

        // 4. Minimalist top status strip drawn above the top backdrop (clears center punch-hole)
        mStatusStripView = new StatusStripView(context);
        LayoutParams stripLp = new LayoutParams(LayoutParams.MATCH_PARENT, dp(40));
        stripLp.gravity = Gravity.TOP;
        addView(mStatusStripView, stripLp);

        // 5. Bottom-left WM10 typography block (calibrated below 176dp UDFPS bottom edge)
        LinearLayout bottomBlock = new LinearLayout(context);
        bottomBlock.setOrientation(LinearLayout.VERTICAL);
        bottomBlock.setPadding(dp(22), 0, dp(68), dp(18));
        LayoutParams bottomLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        bottomLp.gravity = Gravity.BOTTOM | Gravity.START;
        addView(bottomBlock, bottomLp);

        mClockView = makeText(context, 64f, mClockTypeface, Color.WHITE, true);
        mClockView.setIncludeFontPadding(false);
        mClockView.setLetterSpacing(-0.025f);
        mClockView.setShadowLayer(dp(3), 0f, dp(1), 0x66000000);
        bottomBlock.addView(mClockView);

        mDateView = makeText(context, 18.5f, mLightTypeface, 0xF2FFFFFF, true);
        mDateView.setIncludeFontPadding(false);
        mDateView.setShadowLayer(dp(2), 0f, dp(1), 0x66000000);
        LinearLayout.LayoutParams dateLp = new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        dateLp.topMargin = dp(2);
        bottomBlock.addView(mDateView, dateLp);

        mDetailLine1View = makeText(context, 13.5f, mRegularTypeface, 0xF0FFFFFF, true);
        mDetailLine1View.setShadowLayer(dp(2), 0f, dp(1), 0x66000000);
        LinearLayout.LayoutParams d1Lp = new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        d1Lp.topMargin = dp(7);
        mDetailLine1View.setVisibility(View.GONE);
        bottomBlock.addView(mDetailLine1View, d1Lp);

        mDetailLine2View = makeText(context, 12.5f, mLightTypeface, 0xCCFFFFFF, true);
        mDetailLine2View.setShadowLayer(dp(2), 0f, dp(1), 0x66000000);
        LinearLayout.LayoutParams d2Lp = new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        d2Lp.topMargin = dp(1);
        mDetailLine2View.setVisibility(View.GONE);
        bottomBlock.addView(mDetailLine2View, d2Lp);

        mQuickStatusRow = new LinearLayout(context);
        mQuickStatusRow.setOrientation(LinearLayout.HORIZONTAL);
        mQuickStatusRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams qsLp = new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, dp(24));
        qsLp.topMargin = dp(8);
        mQuickStatusRow.setVisibility(View.GONE);
        bottomBlock.addView(mQuickStatusRow, qsLp);

        // 6. Bottom-right minimalist WM10 corner shortcut (camera / flashlight / custom app / hidden)
        mCameraBtn = new FrameLayout(context);
        mCameraGlyph = new WireGlyphView(context, WireGlyphView.GLYPH_CAMERA);
        mCameraBtn.addView(mCameraGlyph, new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        mCameraIconView = new ImageView(context);
        mCameraIconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        mCameraIconView.setVisibility(View.GONE);
        LayoutParams camIconLp = new LayoutParams(dp(26), dp(26));
        camIconLp.gravity = Gravity.CENTER;
        mCameraBtn.addView(mCameraIconView, camIconLp);

        LayoutParams camLp = new LayoutParams(dp(52), dp(52));
        camLp.gravity = Gravity.BOTTOM | Gravity.END;
        camLp.rightMargin = dp(14);
        camLp.bottomMargin = dp(14);
        addView(mCameraBtn, camLp);

        updateClockAndDate();
    }

    private Typeface buildVariableTypeface(int weight, String fallbackFamily) {
        try {
            File flex = new File("/system/fonts/RobotoFlex-Regular.ttf");
            if (flex.exists() && flex.canRead()) {
                return new Typeface.Builder(flex)
                        .setFontVariationSettings(new FontVariationAxis[]{
                                new FontVariationAxis("wght", weight)
                        })
                        .build();
            }
        } catch (Throwable ignored) {
        }
        try {
            return Typeface.create(Typeface.create(fallbackFamily, Typeface.NORMAL), weight, false);
        } catch (Throwable ignored) {
            return Typeface.create(fallbackFamily, Typeface.NORMAL);
        }
    }

    private TextView makeText(Context ctx, float sp, Typeface tf, int color, boolean singleLine) {
        TextView tv = new TextView(ctx);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTypeface(tf);
        tv.setTextColor(color);
        if (singleLine) {
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
        }
        return tv;
    }

    void updateClockAndDate() {
        Date now = new Date();
        boolean is24h = DateFormat.is24HourFormat(getContext());
        String clockText = WpLockLogic.formatClockText(now, is24h);
        List<Integer> redIndices = WpLockLogic.onePlusRedDigitIndices(clockText);
        if (redIndices.isEmpty()) {
            mClockView.setText(clockText);
        } else {
            SpannableString ss = new SpannableString(clockText);
            for (int idx : redIndices) {
                ss.setSpan(new ForegroundColorSpan(WpLockLogic.ONEPLUS_RED),
                        idx, idx + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            mClockView.setText(ss);
        }
        mDateView.setText(WpLockLogic.formatWm10Date(now, Locale.getDefault()));
    }

    void setWallpaperBitmap(Bitmap bmp) {
        if (bmp != null && !bmp.isRecycled()) {
            mWallpaperView.setImageBitmap(bmp);
        }
    }

    void setWallpaperDrawable(Drawable drawable) {
        if (drawable != null) {
            mWallpaperView.setImageDrawable(drawable);
        }
    }

    void setCornerShortcut(int mode, Drawable drawable, boolean fromIconPack, boolean flashlightOn) {
        mCornerMode = mode;
        mFlashlightOn = flashlightOn;
        if (mode == CORNER_MODE_NONE) {
            mCameraBtn.setVisibility(View.GONE);
            mCameraIconView.setImageDrawable(null);
            return;
        }
        mCameraBtn.setVisibility(View.VISIBLE);
        if (mode == CORNER_MODE_FLASHLIGHT) {
            mCameraIconView.setImageDrawable(null);
            mCameraIconView.setVisibility(View.GONE);
            mCameraGlyph.setGlyph(flashlightOn
                    ? WireGlyphView.GLYPH_FLASHLIGHT_ON : WireGlyphView.GLYPH_FLASHLIGHT);
            mCameraGlyph.setVisibility(View.VISIBLE);
            return;
        }
        if (drawable != null) {
            if (fromIconPack) {
                mCameraIconView.setImageDrawable(drawable);
                mCameraIconView.setVisibility(View.VISIBLE);
                mCameraGlyph.setVisibility(View.GONE);
                return;
            }
            Bitmap mono = toMonochromeBadgeBitmap(drawable, dp(28));
            if (mono != null) {
                mCameraIconView.setImageBitmap(mono);
                mCameraIconView.setVisibility(View.VISIBLE);
                mCameraGlyph.setVisibility(View.GONE);
                return;
            }
        }
        mCameraIconView.setImageDrawable(null);
        mCameraIconView.setVisibility(View.GONE);
        mCameraGlyph.setGlyph(mode == CORNER_MODE_APP
                ? WireGlyphView.GLYPH_APP : WireGlyphView.GLYPH_CAMERA);
        mCameraGlyph.setVisibility(View.VISIBLE);
    }

    void setFlashlightActive(boolean on) {
        if (mFlashlightOn == on) {
            return;
        }
        mFlashlightOn = on;
        if (mCornerMode == CORNER_MODE_FLASHLIGHT) {
            mCameraGlyph.setGlyph(on
                    ? WireGlyphView.GLYPH_FLASHLIGHT_ON : WireGlyphView.GLYPH_FLASHLIGHT);
        }
    }

    void setBatteryAndNetwork(int pct, boolean charging, boolean wifiConnected) {
        mBatteryPct = pct;
        mCharging = charging;
        mWifiConnected = wifiConnected;
        mStatusStripView.invalidate();
    }

    void setFaceUnlockedHint(boolean faceUnlocked) {
        if (mFaceUnlocked == faceUnlocked) {
            return;
        }
        mFaceUnlocked = faceUnlocked;
        if (faceUnlocked) {
            boolean zh = "zh".equals(Locale.getDefault().getLanguage());
            mHelloView.setText(zh ? "Hello，上滑解锁" : "Hello, swipe up to unlock");
            mHelloView.setAlpha(0f);
            mHelloView.setVisibility(View.VISIBLE);
            mHelloView.animate().alpha(1f).setDuration(180).start();
        } else {
            mHelloView.animate().cancel();
            mHelloView.setVisibility(View.GONE);
        }
    }

    void setMediaState(boolean active, String title, String artist, Bitmap art, boolean playing) {
        if (!active || (TextUtils.isEmpty(title) && TextUtils.isEmpty(artist))) {
            mMediaBar.setVisibility(View.GONE);
            updateHelloTopMargin(false);
            return;
        }
        mMediaTitleView.setText(title != null ? title : "");
        if (TextUtils.isEmpty(artist)) {
            mMediaArtistView.setVisibility(View.GONE);
        } else {
            mMediaArtistView.setText(artist);
            mMediaArtistView.setVisibility(View.VISIBLE);
        }
        if (art != null && !art.isRecycled()) {
            mMediaArtView.setImageBitmap(art);
            mMediaArtView.setVisibility(View.VISIBLE);
        } else {
            mMediaArtView.setVisibility(View.GONE);
        }
        mMediaPlayPauseBtn.setGlyph(playing ? WireGlyphView.GLYPH_PAUSE : WireGlyphView.GLYPH_PLAY);
        mMediaBar.setVisibility(View.VISIBLE);
        updateHelloTopMargin(true);
    }

    private void updateHelloTopMargin(boolean mediaVisible) {
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) mHelloView.getLayoutParams();
        int target = mediaVisible ? dp(12) : dp(54);
        if (lp != null && lp.topMargin != target) {
            lp.topMargin = target;
            mHelloView.setLayoutParams(lp);
        }
    }

    void setNotifications(List<WpLockLogic.RawNotif> notifs, String nextAlarmText) {
        boolean zh = "zh".equals(Locale.getDefault().getLanguage());
        WpLockLogic.DetailedStatus detail = WpLockLogic.buildDetailedStatus(
                notifs, mCharging, mBatteryPct, nextAlarmText, zh);
        if (detail.isEmpty()) {
            mDetailLine1View.setVisibility(View.GONE);
            mDetailLine2View.setVisibility(View.GONE);
        } else {
            mDetailLine1View.setText(detail.line1);
            mDetailLine1View.setVisibility(View.VISIBLE);
            if (detail.line2.isEmpty()) {
                mDetailLine2View.setVisibility(View.GONE);
            } else {
                mDetailLine2View.setText(detail.line2);
                mDetailLine2View.setVisibility(View.VISIBLE);
            }
        }

        List<WpLockLogic.QuickBadge> badges = WpLockLogic.buildQuickBadges(notifs);
        mQuickStatusRow.removeAllViews();
        if (badges.isEmpty()) {
            mQuickStatusRow.setVisibility(View.GONE);
            return;
        }
        Context ctx = getContext();
        for (int i = 0; i < badges.size(); i++) {
            WpLockLogic.QuickBadge b = badges.get(i);
            LinearLayout item = new LinearLayout(ctx);
            item.setOrientation(LinearLayout.HORIZONTAL);
            item.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams itemLp = new LinearLayout.LayoutParams(
                    LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            if (i > 0) {
                itemLp.leftMargin = dp(14);
            }

            ImageView iv = new ImageView(ctx);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            int iconSizeDp = 18;
            if (b.fromIconPack && b.iconPayload instanceof Drawable) {
                iv.setImageDrawable((Drawable) b.iconPayload);
                iconSizeDp = 21;
            } else {
                Bitmap mono = b.iconPayload instanceof Drawable
                        ? toMonochromeBadgeBitmap((Drawable) b.iconPayload, dp(20))
                        : null;
                if (mono != null) {
                    iv.setImageBitmap(mono);
                } else {
                    iv.setImageDrawable(new FallbackDotDrawable());
                }
            }
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(iconSizeDp), dp(iconSizeDp));
            iconLp.rightMargin = dp(5);
            item.addView(iv, iconLp);

            TextView countTv = makeText(ctx, 13.5f, mLightTypeface, 0xF0FFFFFF, true);
            countTv.setText(String.valueOf(b.count));
            item.addView(countTv);

            mQuickStatusRow.addView(item, itemLp);
        }
        mQuickStatusRow.setVisibility(View.VISIBLE);
    }

    void resetCurtainImmediate() {
        cancelActiveAnim();
        mDismissing = false;
        mTracking = false;
        mDragging = false;
        if (mPressedControl != 0) {
            setControlPressedFeedback(mPressedControl, false);
            mPressedControl = 0;
        }
        recycleVelocityTracker();
        setCurtainWallpaperActive(false);
        setTranslationY(0f);
        setAlpha(1f);
    }

    private void setCurtainWallpaperActive(boolean active) {
        int vis = (active && mWallpaperView.getDrawable() != null) ? View.VISIBLE : View.INVISIBLE;
        if (mWallpaperView.getVisibility() != vis) {
            mWallpaperView.setVisibility(vis);
        }
    }

    boolean isDismissing() {
        return mDismissing;
    }

    /**
     * Handles touch events routed from NotificationShadeWindowView.dispatchTouchEvent.
     * Returns true when this curtain consumes the event, false to let SystemUI handle it
     * (top-edge shade pull-down or OnePlus 12 optical UDFPS touch area).
     */
    boolean handleWindowTouch(MotionEvent ev) {
        if (getVisibility() != View.VISIBLE || mDismissing) {
            return false;
        }
        int action = ev.getActionMasked();
        float rawX = ev.getRawX();
        float rawY = ev.getRawY();

        if (action == MotionEvent.ACTION_DOWN) {
            mTracking = false;
            mDragging = false;
            mPressedControl = 0;
            recycleVelocityTracker();

            // Let top-edge status bar pull-down open ColorOS notification shade / QS natively.
            if (rawY < dp(42)) {
                return false;
            }
            // Check direct tap controls first (media buttons + bottom-right corner shortcut).
            int hit = hitTestControl(rawX, rawY, false);
            if (hit != 0) {
                mPressedControl = hit;
                mDownRawX = rawX;
                mDownRawY = rawY;
                setControlPressedFeedback(hit, true);
                return true;
            }
            // Leave OnePlus 12 optical fingerprint sensor area completely untouched.
            if (WpLockLogic.isInsideUdfpsZone(rawX, rawY, getWidth(), getHeight(),
                    UDFPS_CENTER_MARGIN_BOTTOM_DP * mDensity, UDFPS_SAFE_RADIUS_DP * mDensity)) {
                return false;
            }

            cancelActiveAnim();
            mTracking = true;
            mDownRawX = rawX;
            mDownRawY = rawY;
            mVelocityTracker = VelocityTracker.obtain();
            mVelocityTracker.addMovement(ev);
            return true;
        }

        if (mPressedControl != 0) {
            if (action == MotionEvent.ACTION_UP) {
                int pressed = mPressedControl;
                mPressedControl = 0;
                setControlPressedFeedback(pressed, false);
                if (hitTestControl(rawX, rawY, true) == pressed && mCallbacks != null) {
                    if (pressed == 4) {
                        mCallbacks.onCornerActionRequested();
                    } else {
                        mCallbacks.onMediaAction(pressed);
                    }
                }
            } else if (action == MotionEvent.ACTION_CANCEL) {
                int pressed = mPressedControl;
                mPressedControl = 0;
                setControlPressedFeedback(pressed, false);
            }
            return true;
        }

        if (!mTracking) {
            return false;
        }

        if (mVelocityTracker != null) {
            mVelocityTracker.addMovement(ev);
        }

        float dy = rawY - mDownRawY;
        float dx = rawX - mDownRawX;

        if (action == MotionEvent.ACTION_MOVE) {
            if (!mDragging && dy < -mTouchSlop && Math.abs(dy) >= Math.abs(dx) * 0.65f) {
                mDragging = true;
                setCurtainWallpaperActive(true);
            }
            if (mDragging) {
                float tx = dy <= 0f ? Math.max(-getHeight(), dy) : dy * 0.08f;
                setTranslationY(tx);
            }
            return true;
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            float vy = 0f;
            if (mVelocityTracker != null) {
                mVelocityTracker.computeCurrentVelocity(1000);
                vy = mVelocityTracker.getYVelocity();
            }
            boolean wasDragging = mDragging;
            mTracking = false;
            mDragging = false;
            recycleVelocityTracker();

            if (wasDragging) {
                if (action == MotionEvent.ACTION_UP
                        && WpLockLogic.shouldDismissOnRelease(dy, vy, getHeight(), mDensity)) {
                    animateCurtainDismiss();
                } else {
                    animateCurtainBack();
                }
            } else if (action == MotionEvent.ACTION_UP) {
                animateTapBounceHint();
            }
            return true;
        }

        return true;
    }

    private int hitTestControl(float rawX, float rawY, boolean generousRelease) {
        float mediaSlop = dp(generousRelease ? 16 : 6);
        float cornerSlop = dp(generousRelease ? 24 : 12);
        if (mMediaBar.getVisibility() == View.VISIBLE) {
            if (isPointInsideView(mMediaPrevBtn, rawX, rawY, mediaSlop)) return MEDIA_PREV;
            if (isPointInsideView(mMediaPlayPauseBtn, rawX, rawY, mediaSlop)) return MEDIA_PLAY_PAUSE;
            if (isPointInsideView(mMediaNextBtn, rawX, rawY, mediaSlop)) return MEDIA_NEXT;
        }
        if (isPointInsideView(mCameraBtn, rawX, rawY, cornerSlop)) {
            return 4;
        }
        return 0;
    }

    private void setControlPressedFeedback(int controlId, boolean pressed) {
        View target = null;
        if (controlId == MEDIA_PREV) target = mMediaPrevBtn;
        else if (controlId == MEDIA_PLAY_PAUSE) target = mMediaPlayPauseBtn;
        else if (controlId == MEDIA_NEXT) target = mMediaNextBtn;
        else if (controlId == 4) target = mCameraBtn;
        if (target == null) return;
        target.setAlpha(pressed ? 0.45f : 1f);
        float s = pressed ? 0.88f : 1f;
        target.setScaleX(s);
        target.setScaleY(s);
    }

    private boolean isPointInsideView(View v, float rawX, float rawY, float slopPx) {
        if (v == null || v.getVisibility() != View.VISIBLE || v.getWidth() <= 0) {
            return false;
        }
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        return rawX >= loc[0] - slopPx && rawX <= loc[0] + v.getWidth() + slopPx
                && rawY >= loc[1] - slopPx && rawY <= loc[1] + v.getHeight() + slopPx;
    }

    private void animateCurtainDismiss() {
        cancelActiveAnim();
        mDismissing = true;
        setCurtainWallpaperActive(true);
        final boolean[] dismissSent = new boolean[]{false};
        final boolean[] cancelled = new boolean[]{false};
        final Runnable sendDismiss = new Runnable() {
            @Override
            public void run() {
                if (!dismissSent[0] && !cancelled[0] && mDismissing) {
                    dismissSent[0] = true;
                    if (mCallbacks != null) {
                        mCallbacks.onDismissRequested();
                    }
                }
            }
        };
        // Overlap KeyguardViewMediator.dismiss() with the curtain exit so there is no dead gap.
        postDelayed(sendDismiss, 45);
        float targetY = -Math.max(getHeight(), 1);
        ObjectAnimator anim = ObjectAnimator.ofFloat(this, View.TRANSLATION_Y, getTranslationY(), targetY);
        anim.setDuration(150);
        anim.setInterpolator(new DecelerateInterpolator(1.6f));
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mActiveAnim == animation) {
                    mActiveAnim = null;
                }
                removeCallbacks(sendDismiss);
                if (cancelled[0]) {
                    return;
                }
                sendDismiss.run();
                setVisibility(View.GONE);
                setCurtainWallpaperActive(false);
                mDismissing = false;
            }

            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled[0] = true;
                removeCallbacks(sendDismiss);
            }
        });
        mActiveAnim = anim;
        anim.start();
    }

    private void animateCurtainBack() {
        cancelActiveAnim();
        ObjectAnimator anim = ObjectAnimator.ofFloat(this, View.TRANSLATION_Y, getTranslationY(), 0f);
        anim.setDuration(210);
        anim.setInterpolator(new DecelerateInterpolator(2.0f));
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mActiveAnim == animation) {
                    mActiveAnim = null;
                    setCurtainWallpaperActive(false);
                }
            }
        });
        mActiveAnim = anim;
        anim.start();
    }

    private void animateTapBounceHint() {
        cancelActiveAnim();
        setCurtainWallpaperActive(true);
        ObjectAnimator up = ObjectAnimator.ofFloat(this, View.TRANSLATION_Y, 0f, -dp(22));
        up.setDuration(110);
        up.setInterpolator(new DecelerateInterpolator(1.5f));
        ObjectAnimator down = ObjectAnimator.ofFloat(this, View.TRANSLATION_Y, -dp(22), 0f);
        down.setDuration(160);
        down.setInterpolator(new DecelerateInterpolator(2.0f));
        AnimatorSet set = new AnimatorSet();
        set.playSequentially(up, down);
        set.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mActiveAnim == animation) {
                    mActiveAnim = null;
                    setCurtainWallpaperActive(false);
                }
            }
        });
        mActiveAnim = set;
        set.start();
    }

    private void cancelActiveAnim() {
        if (mActiveAnim != null) {
            mActiveAnim.cancel();
            mActiveAnim = null;
        }
    }

    private void recycleVelocityTracker() {
        if (mVelocityTracker != null) {
            mVelocityTracker.recycle();
            mVelocityTracker = null;
        }
    }

    private Bitmap toMonochromeBadgeBitmap(Drawable d, int sizePx) {
        if (d == null || sizePx <= 0) return null;
        try {
            Bitmap bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            Drawable copy = d.getConstantState() != null ? d.getConstantState().newDrawable() : d;
            copy.setBounds(0, 0, sizePx, sizePx);
            copy.draw(c);
            int[] pixels = new int[sizePx * sizePx];
            bmp.getPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx);
            if (!WpLockLogic.extractMonochromePixels(pixels, sizePx, sizePx)) {
                bmp.recycle();
                return null;
            }
            bmp.setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx);
            return bmp;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private int dp(float v) {
        return Math.round(v * mDensity);
    }

    /** Minimalist WM10 status icons drawn on left & right of top strip (clears center cutout). */
    private final class StatusStripView extends View {
        private final Paint mStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mText = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mRect = new RectF();

        StatusStripView(Context ctx) {
            super(ctx);
            mStroke.setStyle(Paint.Style.STROKE);
            mStroke.setColor(0xE8FFFFFF);
            mStroke.setStrokeWidth(1.25f * mDensity);

            mFill.setStyle(Paint.Style.FILL);
            mFill.setColor(0xE8FFFFFF);

            mText.setColor(0xE8FFFFFF);
            mText.setTextSize(11.5f * mDensity);
            mText.setTypeface(mLightTypeface);
            mText.setTextAlign(Paint.Align.RIGHT);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            float cy = h * 0.58f;

            // Left: minimalist WM10 wireframe Wi-Fi arcs when connected
            if (mWifiConnected) {
                float cx = 24f * mDensity;
                float baseY = cy + 4.5f * mDensity;
                canvas.drawCircle(cx, baseY, 1.3f * mDensity, mFill);
                for (int i = 1; i <= 3; i++) {
                    float r = i * 3.5f * mDensity;
                    mRect.set(cx - r, baseY - r, cx + r, baseY + r);
                    canvas.drawArc(mRect, 225f, 90f, false, mStroke);
                }
            }

            // Right: WM10 horizontal wireframe battery + percentage
            if (mBatteryPct >= 0) {
                float right = w - 20f * mDensity;
                float capW = 2f * mDensity;
                float capH = 4.5f * mDensity;
                float bodyW = 20f * mDensity;
                float bodyH = 10f * mDensity;
                float bodyLeft = right - capW - bodyW;
                float bodyTop = cy - bodyH * 0.5f;

                // Battery terminal nub
                canvas.drawRect(right - capW, cy - capH * 0.5f, right, cy + capH * 0.5f, mFill);
                // Battery shell (sharp WM10 rectangle)
                mRect.set(bodyLeft, bodyTop, bodyLeft + bodyW, bodyTop + bodyH);
                canvas.drawRect(mRect, mStroke);
                // Charge level fill
                float pad = 2f * mDensity;
                float frac = Math.max(0f, Math.min(1f, mBatteryPct / 100f));
                float fillW = (bodyW - pad * 2f) * frac;
                if (fillW > 0.5f) {
                    int prevColor = mFill.getColor();
                    if (mBatteryPct <= 15 && !mCharging) {
                        mFill.setColor(WpLockLogic.ONEPLUS_RED);
                    }
                    canvas.drawRect(bodyLeft + pad, bodyTop + pad,
                            bodyLeft + pad + fillW, bodyTop + bodyH - pad, mFill);
                    mFill.setColor(prevColor);
                }

                String label = mBatteryPct + "%";
                Paint.FontMetrics fm = mText.getFontMetrics();
                float textY = cy - (fm.ascent + fm.descent) * 0.5f;
                float textRight = bodyLeft - 6f * mDensity;
                canvas.drawText(label, textRight, textY, mText);

                if (mCharging) {
                    // Crisp monochrome WM10 lightning bolt to the left of percentage
                    float boltCx = textRight - mText.measureText(label) - 8f * mDensity;
                    Path bolt = new Path();
                    bolt.moveTo(boltCx + 1.2f * mDensity, cy - 5.2f * mDensity);
                    bolt.lineTo(boltCx - 3.0f * mDensity, cy + 0.4f * mDensity);
                    bolt.lineTo(boltCx + 0.3f * mDensity, cy + 0.4f * mDensity);
                    bolt.lineTo(boltCx - 1.2f * mDensity, cy + 5.2f * mDensity);
                    bolt.lineTo(boltCx + 3.0f * mDensity, cy - 0.4f * mDensity);
                    bolt.lineTo(boltCx - 0.3f * mDensity, cy - 0.4f * mDensity);
                    bolt.close();
                    canvas.drawPath(bolt, mFill);
                }
            }
        }
    }

    /** Crisp 1.3dp wireframe glyphs (WM10 MDL2 style) for media controls and camera shortcut. */
    private final class WireGlyphView extends View {
        static final int GLYPH_PREV = 1;
        static final int GLYPH_PLAY = 2;
        static final int GLYPH_PAUSE = 3;
        static final int GLYPH_NEXT = 4;
        static final int GLYPH_CAMERA = 5;
        static final int GLYPH_FLASHLIGHT = 6;
        static final int GLYPH_FLASHLIGHT_ON = 7;
        static final int GLYPH_APP = 8;

        private int mGlyph;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();
        private final RectF mRect = new RectF();

        WireGlyphView(Context ctx, int glyph) {
            super(ctx);
            mGlyph = glyph;
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setColor(0xEBFFFFFF);
            mPaint.setStrokeWidth(1.4f * mDensity);
            mPaint.setStrokeCap(Paint.Cap.SQUARE);
            mPaint.setStrokeJoin(Paint.Join.MITER);
        }

        void setGlyph(int glyph) {
            if (mGlyph != glyph) {
                mGlyph = glyph;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float s = 6.5f * mDensity;

            switch (mGlyph) {
                case GLYPH_PREV: {
                    canvas.drawLine(cx - s, cy - s, cx - s, cy + s, mPaint);
                    mPath.reset();
                    mPath.moveTo(cx + s, cy - s);
                    mPath.lineTo(cx - s * 0.45f, cy);
                    mPath.lineTo(cx + s, cy + s);
                    mPath.close();
                    canvas.drawPath(mPath, mPaint);
                    break;
                }
                case GLYPH_NEXT: {
                    canvas.drawLine(cx + s, cy - s, cx + s, cy + s, mPaint);
                    mPath.reset();
                    mPath.moveTo(cx - s, cy - s);
                    mPath.lineTo(cx + s * 0.45f, cy);
                    mPath.lineTo(cx - s, cy + s);
                    mPath.close();
                    canvas.drawPath(mPath, mPaint);
                    break;
                }
                case GLYPH_PLAY: {
                    mPath.reset();
                    mPath.moveTo(cx - s * 0.7f, cy - s);
                    mPath.lineTo(cx + s, cy);
                    mPath.lineTo(cx - s * 0.7f, cy + s);
                    mPath.close();
                    canvas.drawPath(mPath, mPaint);
                    break;
                }
                case GLYPH_PAUSE: {
                    float dx = 3.5f * mDensity;
                    canvas.drawLine(cx - dx, cy - s, cx - dx, cy + s, mPaint);
                    canvas.drawLine(cx + dx, cy - s, cx + dx, cy + s, mPaint);
                    break;
                }
                case GLYPH_CAMERA: {
                    float bw = 10.5f * mDensity;
                    float bh = 7.2f * mDensity;
                    mRect.set(cx - bw, cy - bh + 1.5f * mDensity, cx + bw, cy + bh + 1.5f * mDensity);
                    canvas.drawRect(mRect, mPaint);
                    // Top viewfinder bump
                    mPath.reset();
                    mPath.moveTo(cx - 4.5f * mDensity, mRect.top);
                    mPath.lineTo(cx - 3.0f * mDensity, mRect.top - 3.0f * mDensity);
                    mPath.lineTo(cx + 3.0f * mDensity, mRect.top - 3.0f * mDensity);
                    mPath.lineTo(cx + 4.5f * mDensity, mRect.top);
                    canvas.drawPath(mPath, mPaint);
                    // Lens circle
                    canvas.drawCircle(cx, mRect.centerY(), 3.8f * mDensity, mPaint);
                    break;
                }
                case GLYPH_FLASHLIGHT:
                case GLYPH_FLASHLIGHT_ON: {
                    boolean on = (mGlyph == GLYPH_FLASHLIGHT_ON);
                    int prevColor = mPaint.getColor();
                    mPaint.setColor(on ? 0xFFFFE082 : 0xEBFFFFFF);
                    float headW = 6.2f * mDensity;
                    float bodyW = 3.1f * mDensity;
                    float topY = cy - (on ? 4.8f : 7.2f) * mDensity;
                    float neckY = topY + 5.2f * mDensity;
                    float botY = topY + 16.0f * mDensity;
                    mPath.reset();
                    mPath.moveTo(cx - headW, topY);
                    mPath.lineTo(cx + headW, topY);
                    mPath.lineTo(cx + bodyW, neckY);
                    mPath.lineTo(cx + bodyW, botY);
                    mPath.lineTo(cx - bodyW, botY);
                    mPath.lineTo(cx - bodyW, neckY);
                    mPath.close();
                    canvas.drawPath(mPath, mPaint);
                    canvas.drawLine(cx, neckY + 3.0f * mDensity, cx, neckY + 6.0f * mDensity, mPaint);
                    if (on) {
                        // Light rays above torch head when active
                        float rayBase = topY - 2.6f * mDensity;
                        canvas.drawLine(cx, rayBase, cx, rayBase - 3.6f * mDensity, mPaint);
                        canvas.drawLine(cx - 4.2f * mDensity, rayBase + 0.5f * mDensity,
                                cx - 6.2f * mDensity, rayBase - 2.6f * mDensity, mPaint);
                        canvas.drawLine(cx + 4.2f * mDensity, rayBase + 0.5f * mDensity,
                                cx + 6.2f * mDensity, rayBase - 2.6f * mDensity, mPaint);
                    }
                    mPaint.setColor(prevColor);
                    break;
                }
                case GLYPH_APP: {
                    float half = 8.0f * mDensity;
                    float gap = 2.6f * mDensity;
                    canvas.drawRect(cx - half, cy - half, cx - gap * 0.5f, cy - gap * 0.5f, mPaint);
                    canvas.drawRect(cx + gap * 0.5f, cy - half, cx + half, cy - gap * 0.5f, mPaint);
                    canvas.drawRect(cx - half, cy + gap * 0.5f, cx - gap * 0.5f, cy + half, mPaint);
                    canvas.drawRect(cx + gap * 0.5f, cy + gap * 0.5f, cx + half, cy + half, mPaint);
                    break;
                }
                default:
                    break;
            }
        }
    }

    /** Minimal wireframe notification placeholder if an app notification provides no smallIcon. */
    private final class FallbackDotDrawable extends Drawable {
        private final Paint mP = new Paint(Paint.ANTI_ALIAS_FLAG);

        FallbackDotDrawable() {
            mP.setStyle(Paint.Style.STROKE);
            mP.setStrokeWidth(1.3f * mDensity);
            mP.setColor(0xF0FFFFFF);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float pad = 2f * mDensity;
            canvas.drawRect(b.left + pad, b.top + pad, b.right - pad, b.bottom - pad, mP);
        }

        @Override public void setAlpha(int alpha) { mP.setAlpha(alpha); }
        @Override public void setColorFilter(android.graphics.ColorFilter cf) { mP.setColorFilter(cf); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }
}
