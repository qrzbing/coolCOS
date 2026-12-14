package dev.coolcos.xposed.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import dev.coolcos.xposed.CoolCosPrefs;
import dev.coolcos.xposed.lockscreen.IconPack;

/**
 * CoolCOS settings UI: lets the user choose which installed icon pack provides icons
 * on the WM10 lock screen (notification quick badges + bottom-right camera shortcut).
 */
public final class MainActivity extends Activity {
    private static final int ACCENT_RED = 0xFFE62F2F;
    private static final int STATUS_OK_GREEN = 0xFF2ECC71;
    private static final int STATUS_WARN_AMBER = 0xFFF39C12;

    private float mDensity;
    private boolean mNight;
    private boolean mZh;
    private int mBgColor;
    private int mCardColor;
    private int mTextPrimary;
    private int mTextSecondary;
    private int mDividerColor;
    private int mRippleColor;
    private int mUncheckedStroke;

    private SharedPreferences mPrefs;
    private boolean mWorldReadableActive;
    private String mSelectedPkg = "";

    private LinearLayout mListContainer;
    private TextView mFooterText;
    private final List<RowHolder> mRows = new ArrayList<>();

    private static final class RowHolder {
        final String pkg;
        final String label;
        final RadioDotView radio;

        RowHolder(String pkg, String label, RadioDotView radio) {
            this.pkg = pkg;
            this.label = label;
            this.radio = radio;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mDensity = getResources().getDisplayMetrics().density;
        mZh = "zh".equals(Locale.getDefault().getLanguage());
        int uiMode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        mNight = (uiMode == Configuration.UI_MODE_NIGHT_YES);
        initPalette();
        configureSystemBars();

        mPrefs = openPrefs();
        mSelectedPkg = safeString(mPrefs.getString(CoolCosPrefs.KEY_LOCK_ICON_PACK, ""));

        setContentView(buildRootView());
    }

    @Override
    protected void onResume() {
        super.onResume();
        mSelectedPkg = safeString(mPrefs.getString(CoolCosPrefs.KEY_LOCK_ICON_PACK, ""));
        populateIconPackList();
    }

    private void initPalette() {
        if (mNight) {
            mBgColor = 0xFF0C0C0E;
            mCardColor = 0xFF18181C;
            mTextPrimary = 0xFFF5F5F7;
            mTextSecondary = 0xFF9898A2;
            mDividerColor = 0x18FFFFFF;
            mRippleColor = 0x22FFFFFF;
            mUncheckedStroke = 0xFF5A5A64;
        } else {
            mBgColor = 0xFFF3F3F6;
            mCardColor = 0xFFFFFFFF;
            mTextPrimary = 0xFF141416;
            mTextSecondary = 0xFF686872;
            mDividerColor = 0x14000000;
            mRippleColor = 0x16000000;
            mUncheckedStroke = 0xFFB0B0BA;
        }
    }

    private void configureSystemBars() {
        getWindow().getDecorView().setBackgroundColor(mBgColor);
        WindowInsetsController ctrl = getWindow().getInsetsController();
        if (ctrl != null) {
            int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            ctrl.setSystemBarsAppearance(mNight ? 0 : mask, mask);
        }
    }

    @SuppressWarnings("deprecation")
    private SharedPreferences openPrefs() {
        try {
            SharedPreferences sp = getSharedPreferences(CoolCosPrefs.PREFS_NAME, Context.MODE_WORLD_READABLE);
            mWorldReadableActive = true;
            return sp;
        } catch (SecurityException e) {
            mWorldReadableActive = false;
            return getSharedPreferences(CoolCosPrefs.PREFS_NAME, Context.MODE_PRIVATE);
        }
    }

    private View buildRootView() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(mBgColor);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);

        final LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        final int padH = dp(18);
        final int padTopBase = dp(20);
        final int padBottomBase = dp(28);
        content.setPadding(padH, padTopBase, padH, padBottomBase);

        scroll.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                content.setPadding(
                        padH + bars.left,
                        padTopBase + bars.top,
                        padH + bars.right,
                        padBottomBase + bars.bottom);
                return insets;
            }
        });

        // Header
        TextView title = new TextView(this);
        title.setText("CoolCOS");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
        title.setTextColor(mTextPrimary);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        content.addView(title);

        // LSPosed shared-prefs status pill
        LinearLayout statusPill = new LinearLayout(this);
        statusPill.setOrientation(LinearLayout.HORIZONTAL);
        statusPill.setGravity(Gravity.CENTER_VERTICAL);
        statusPill.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setCornerRadius(dp(10));
        pillBg.setColor(mWorldReadableActive
                ? (mNight ? 0x1F2ECC71 : 0x1A2ECC71)
                : (mNight ? 0x26F39C12 : 0x20F39C12));
        statusPill.setBackground(pillBg);
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pillLp.topMargin = dp(12);

        View dot = new View(this);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(mWorldReadableActive ? STATUS_OK_GREEN : STATUS_WARN_AMBER);
        dot.setBackground(dotBg);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotLp.rightMargin = dp(8);
        statusPill.addView(dot, dotLp);

        TextView statusTv = new TextView(this);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        statusTv.setTextColor(mTextPrimary);
        statusTv.setText(mWorldReadableActive
                ? (mZh ? "LSPosed 已激活 · 修改后锁屏即时生效" : "LSPosed active · changes apply immediately")
                : (mZh ? "未检测到 LSPosed 激活：请先在 LSPosed 中启用 CoolCOS 并重启本应用"
                        : "LSPosed inactive: enable CoolCOS in LSPosed Manager and reopen"));
        statusPill.addView(statusTv);
        content.addView(statusPill, pillLp);

        // Section label
        TextView sectionTitle = new TextView(this);
        sectionTitle.setText(mZh ? "锁屏图标包" : "Lock Screen Icon Pack");
        sectionTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        sectionTitle.setTextColor(ACCENT_RED);
        sectionTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams secLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        secLp.topMargin = dp(24);
        secLp.leftMargin = dp(4);
        content.addView(sectionTitle, secLp);

        TextView sectionHint = new TextView(this);
        sectionHint.setText(mZh
                ? "选择锁屏未读通知和右下角相机使用的图标包；未收录的应用自动回退通知默认图标。"
                : "Applied to lock screen unread badges and the camera shortcut. Unmapped apps fall back to notification icons.");
        sectionHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        sectionHint.setTextColor(mTextSecondary);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hintLp.topMargin = dp(4);
        hintLp.leftMargin = dp(4);
        hintLp.rightMargin = dp(4);
        content.addView(sectionHint, hintLp);

        // Card container for radio list
        mListContainer = new LinearLayout(this);
        mListContainer.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setCornerRadius(dp(16));
        cardBg.setColor(mCardColor);
        mListContainer.setBackground(cardBg);
        mListContainer.setClipToOutline(true);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.topMargin = dp(12);
        content.addView(mListContainer, cardLp);

        // Footer status text
        mFooterText = new TextView(this);
        mFooterText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        mFooterText.setTextColor(mTextSecondary);
        LinearLayout.LayoutParams footLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        footLp.topMargin = dp(14);
        footLp.leftMargin = dp(4);
        footLp.rightMargin = dp(4);
        content.addView(mFooterText, footLp);

        scroll.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    private void populateIconPackList() {
        mListContainer.removeAllViews();
        mRows.clear();

        List<IconPack.PackInfo> packs = IconPack.discoverInstalled(this);
        String defaultTitle = mZh ? "系统默认" : "System Default";
        String defaultSub = mZh
                ? "使用通知自带图标并自动提取白色剪影"
                : "Use notification icons with monochrome silhouette extraction";
        addPackRow("", defaultTitle, defaultSub, null, false);

        boolean selectedFound = mSelectedPkg.isEmpty();
        for (int i = 0; i < packs.size(); i++) {
            IconPack.PackInfo p = packs.get(i);
            if (p.packageName.equals(mSelectedPkg)) {
                selectedFound = true;
            }
            addDivider();
            addPackRow(p.packageName, p.label, p.packageName, p.icon, false);
        }

        if (!selectedFound) {
            addDivider();
            addPackRow(
                    mSelectedPkg,
                    mZh ? "已卸载的图标包" : "Uninstalled icon pack",
                    mSelectedPkg,
                    null,
                    true);
        }

        if (packs.isEmpty()) {
            addDivider();
            TextView empty = new TextView(this);
            empty.setText(mZh
                    ? "未检测到第三方图标包（支持 ADW / Nova 规范，如 Arcticons、Whicons）"
                    : "No third-party icon packs detected (ADW / Nova compatible)");
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            empty.setTextColor(mTextSecondary);
            empty.setPadding(dp(16), dp(14), dp(16), dp(14));
            mListContainer.addView(empty);
        }

        updateSelectionUi();
    }

    private void addDivider() {
        View div = new View(this);
        div.setBackgroundColor(mDividerColor);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(mDensity * 0.6f)));
        lp.leftMargin = dp(68);
        mListContainer.addView(div, lp);
    }

    private void addPackRow(
            final String pkg,
            final String titleText,
            String subtitleText,
            Drawable iconDrawable,
            boolean missing) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(14), dp(16), dp(14));
        row.setClickable(true);
        row.setFocusable(true);
        row.setBackground(new RippleDrawable(
                ColorStateList.valueOf(mRippleColor), null, null));

        // Leading icon (40dp); give non-adaptive packs (e.g. white-on-transparent Whicons)
        // a dark rounded backdrop so they stay legible in light mode.
        if (iconDrawable != null) {
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setImageDrawable(iconDrawable);
            if (!(iconDrawable instanceof AdaptiveIconDrawable)) {
                GradientDrawable iconBg = new GradientDrawable();
                iconBg.setCornerRadius(dp(10));
                iconBg.setColor(0xFF1E1E24);
                iv.setBackground(iconBg);
                int pad = dp(6);
                iv.setPadding(pad, pad, pad, pad);
            }
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(40), dp(40));
            iconLp.rightMargin = dp(14);
            row.addView(iv, iconLp);
        } else {
            DefaultBadgeView placeholder = new DefaultBadgeView(this, missing);
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(40), dp(40));
            iconLp.rightMargin = dp(14);
            row.addView(placeholder, iconLp);
        }

        // Title + subtitle column
        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colLp.rightMargin = dp(12);

        TextView titleTv = new TextView(this);
        titleTv.setText(titleText);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        titleTv.setTextColor(missing ? mTextSecondary : mTextPrimary);
        titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(titleTv);

        TextView subTv = new TextView(this);
        subTv.setText(subtitleText);
        subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        subTv.setTextColor(mTextSecondary);
        subTv.setMaxLines(2);
        subTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(2);
        textCol.addView(subTv, subLp);
        row.addView(textCol, colLp);

        // Trailing radio dot
        RadioDotView radio = new RadioDotView(this);
        row.addView(radio, new LinearLayout.LayoutParams(dp(22), dp(22)));

        final RowHolder holder = new RowHolder(pkg, titleText, radio);
        mRows.add(holder);

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectIconPack(pkg, titleText);
            }
        });

        mListContainer.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void selectIconPack(String pkg, String label) {
        if (!mWorldReadableActive) {
            Toast.makeText(this,
                    mZh ? "请先在 LSPosed 中启用 CoolCOS 并重新打开" : "Enable CoolCOS in LSPosed first",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        String normalized = safeString(pkg);
        if (normalized.equals(mSelectedPkg)) {
            return;
        }
        mSelectedPkg = normalized;
        mPrefs.edit().putString(CoolCosPrefs.KEY_LOCK_ICON_PACK, normalized).commit();

        Intent notify = new Intent(CoolCosPrefs.ACTION_CONFIG_CHANGED);
        notify.setPackage(CoolCosPrefs.SYSTEMUI_PKG);
        sendBroadcast(notify);

        updateSelectionUi();
        Toast.makeText(this,
                mZh ? ("锁屏图标已切换为：" + label) : ("Lock screen icons: " + label),
                Toast.LENGTH_SHORT).show();
    }

    private void updateSelectionUi() {
        String currentLabel = mZh ? "系统默认" : "System Default";
        for (int i = 0; i < mRows.size(); i++) {
            RowHolder r = mRows.get(i);
            boolean checked = r.pkg.equals(mSelectedPkg);
            r.radio.setChecked(checked);
            if (checked) {
                currentLabel = r.label;
            }
        }
        mFooterText.setText(mZh
                ? ("当前生效：" + currentLabel + " · 无需重启系统界面")
                : ("Active: " + currentLabel + " · no SystemUI restart needed"));
    }

    private static String safeString(String s) {
        return s == null ? "" : s.trim();
    }

    private int dp(float v) {
        return Math.round(v * mDensity);
    }

    /** Crisp custom radio indicator matching CoolCOS accent color. */
    private final class RadioDotView extends View {
        private final Paint mStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean mChecked;

        RadioDotView(Context ctx) {
            super(ctx);
            mStroke.setStyle(Paint.Style.STROKE);
            mStroke.setStrokeWidth(2f * mDensity);
            mFill.setStyle(Paint.Style.FILL);
            mFill.setColor(ACCENT_RED);
        }

        void setChecked(boolean checked) {
            if (mChecked != checked) {
                mChecked = checked;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float outerR = Math.min(cx, cy) - 1.5f * mDensity;
            mStroke.setColor(mChecked ? ACCENT_RED : mUncheckedStroke);
            canvas.drawCircle(cx, cy, outerR, mStroke);
            if (mChecked) {
                canvas.drawCircle(cx, cy, outerR * 0.52f, mFill);
            }
        }
    }

    /** Minimal Metro-style glyph badge for the built-in "System Default" row. */
    private final class DefaultBadgeView extends View {
        private final Paint mBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mTile = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean mMissing;

        DefaultBadgeView(Context ctx, boolean missing) {
            super(ctx);
            mMissing = missing;
            mBg.setColor(mNight ? 0xFF26262C : 0xFFE6E6EC);
            mTile.setColor(missing ? mTextSecondary : mTextPrimary);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float r = 10f * mDensity;
            canvas.drawRoundRect(0, 0, w, h, r, r, mBg);
            float pad = w * 0.28f;
            float gap = w * 0.08f;
            float cell = (w - pad * 2f - gap) * 0.5f;
            if (mMissing) {
                mTile.setStyle(Paint.Style.STROKE);
                mTile.setStrokeWidth(1.6f * mDensity);
                canvas.drawRect(pad, pad, w - pad, h - pad, mTile);
            } else {
                mTile.setStyle(Paint.Style.FILL);
                int prev = mTile.getColor();
                mTile.setColor(ACCENT_RED);
                canvas.drawRect(pad, pad, pad + cell, pad + cell, mTile);
                mTile.setColor(prev);
                canvas.drawRect(pad + cell + gap, pad, w - pad, pad + cell, mTile);
                canvas.drawRect(pad, pad + cell + gap, pad + cell, h - pad, mTile);
                canvas.drawRect(pad + cell + gap, pad + cell + gap, w - pad, h - pad, mTile);
            }
        }
    }
}
