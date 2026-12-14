package dev.coolcos.xposed.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dev.coolcos.xposed.CoolCosPrefs;
import dev.coolcos.xposed.lockscreen.IconPack;
import dev.coolcos.xposed.lockscreen.WpLockLogic;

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
    private String mCornerAction = WpLockLogic.CORNER_CAMERA;

    private LinearLayout mListContainer;
    private LinearLayout mCornerContainer;
    private TextView mFooterText;
    private final List<RowHolder> mRows = new ArrayList<>();
    private final List<RowHolder> mCornerRows = new ArrayList<>();
    private volatile List<AppEntry> mCachedApps;

    private static final class RowHolder {
        final String key;
        final String label;
        final RadioDotView radio;

        RowHolder(String key, String label, RadioDotView radio) {
            this.key = key;
            this.label = label;
            this.radio = radio;
        }
    }

    private static final class AppEntry {
        final String pkg;
        final String label;
        final String searchKey;
        final Drawable icon;

        AppEntry(String pkg, String label, Drawable icon) {
            this.pkg = pkg;
            this.label = label;
            this.searchKey = (label + " " + pkg).toLowerCase(Locale.ROOT);
            this.icon = icon;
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
        mCornerAction = WpLockLogic.normalizeCornerAction(
                mPrefs.getString(CoolCosPrefs.KEY_LOCK_CORNER_ACTION, WpLockLogic.CORNER_CAMERA));

        setContentView(buildRootView());
    }

    @Override
    protected void onResume() {
        super.onResume();
        mSelectedPkg = safeString(mPrefs.getString(CoolCosPrefs.KEY_LOCK_ICON_PACK, ""));
        mCornerAction = WpLockLogic.normalizeCornerAction(
                mPrefs.getString(CoolCosPrefs.KEY_LOCK_CORNER_ACTION, WpLockLogic.CORNER_CAMERA));
        populateIconPackList();
        populateCornerList();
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

        // Card container for icon pack radio list
        mListContainer = makeCardContainer();
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.topMargin = dp(12);
        content.addView(mListContainer, cardLp);

        // Corner shortcut section
        TextView cornerTitle = new TextView(this);
        cornerTitle.setText(mZh ? "锁屏右下角快捷方式" : "Lock Screen Corner Shortcut");
        cornerTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        cornerTitle.setTextColor(ACCENT_RED);
        cornerTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams cSecLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cSecLp.topMargin = dp(24);
        cSecLp.leftMargin = dp(4);
        content.addView(cornerTitle, cSecLp);

        TextView cornerHint = new TextView(this);
        cornerHint.setText(mZh
                ? "点击锁屏右下角图标触发的动作；选择应用时自动匹配当前图标包。"
                : "Action triggered by tapping the bottom-right lock screen icon; apps follow the active icon pack.");
        cornerHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        cornerHint.setTextColor(mTextSecondary);
        LinearLayout.LayoutParams cHintLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cHintLp.topMargin = dp(4);
        cHintLp.leftMargin = dp(4);
        cHintLp.rightMargin = dp(4);
        content.addView(cornerHint, cHintLp);

        mCornerContainer = makeCardContainer();
        LinearLayout.LayoutParams cCardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cCardLp.topMargin = dp(12);
        content.addView(mCornerContainer, cCardLp);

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

    private LinearLayout makeCardContainer() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setCornerRadius(dp(16));
        cardBg.setColor(mCardColor);
        box.setBackground(cardBg);
        box.setClipToOutline(true);
        return box;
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

    private void addDivider(LinearLayout container) {
        View div = new View(this);
        div.setBackgroundColor(mDividerColor);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(mDensity * 0.6f)));
        lp.leftMargin = dp(68);
        container.addView(div, lp);
    }

    private void addDivider() {
        addDivider(mListContainer);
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

    private void populateCornerList() {
        mCornerContainer.removeAllViews();
        mCornerRows.clear();

        addCornerRow(
                WpLockLogic.CORNER_CAMERA,
                mZh ? "相机（默认）" : "Camera (Default)",
                mZh ? "锁屏直接启动系统相机" : "Launch system camera over lock screen",
                null,
                CornerGlyphBadgeView.KIND_CAMERA,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        selectCornerAction(WpLockLogic.CORNER_CAMERA, mZh ? "相机" : "Camera");
                    }
                });

        addDivider(mCornerContainer);
        addCornerRow(
                WpLockLogic.CORNER_FLASHLIGHT,
                mZh ? "手电筒" : "Flashlight",
                mZh ? "锁屏一键开关闪光灯，无需解锁" : "Toggle torch right on the lock screen",
                null,
                CornerGlyphBadgeView.KIND_FLASHLIGHT,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        selectCornerAction(WpLockLogic.CORNER_FLASHLIGHT, mZh ? "手电筒" : "Flashlight");
                    }
                });

        addDivider(mCornerContainer);
        String customPkg = WpLockLogic.cornerTargetPackage(mCornerAction);
        Drawable customAppIcon = null;
        String customSub;
        String customTitle = mZh ? "自定义应用" : "Custom App";
        if (customPkg != null) {
            String appName = resolveAppLabel(customPkg);
            customAppIcon = resolveAppIcon(customPkg);
            customSub = mZh
                    ? (appName + " (" + customPkg + ") · 点击更换")
                    : (appName + " (" + customPkg + ") · tap to change");
        } else {
            customSub = mZh
                    ? "选择任意已安装应用（点击后解锁打开）"
                    : "Pick any installed app (unlocks and opens)";
        }
        addCornerRow(
                WpLockLogic.CORNER_PKG_PREFIX,
                customTitle,
                customSub,
                customAppIcon,
                CornerGlyphBadgeView.KIND_APP,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showAppPickerDialog();
                    }
                });

        addDivider(mCornerContainer);
        addCornerRow(
                WpLockLogic.CORNER_NONE,
                mZh ? "隐藏按钮" : "Hidden",
                mZh ? "不显示锁屏右下角快捷方式" : "Hide the bottom-right shortcut button",
                null,
                CornerGlyphBadgeView.KIND_NONE,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        selectCornerAction(WpLockLogic.CORNER_NONE, mZh ? "已隐藏" : "Hidden");
                    }
                });

        updateSelectionUi();
    }

    private void addCornerRow(
            String key,
            String titleText,
            String subtitleText,
            Drawable customIcon,
            int badgeKind,
            View.OnClickListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(14), dp(16), dp(14));
        row.setClickable(true);
        row.setFocusable(true);
        row.setBackground(new RippleDrawable(
                ColorStateList.valueOf(mRippleColor), null, null));

        if (customIcon != null) {
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setImageDrawable(customIcon);
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(40), dp(40));
            iconLp.rightMargin = dp(14);
            row.addView(iv, iconLp);
        } else {
            CornerGlyphBadgeView badge = new CornerGlyphBadgeView(this, badgeKind);
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(40), dp(40));
            iconLp.rightMargin = dp(14);
            row.addView(badge, iconLp);
        }

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colLp.rightMargin = dp(12);

        TextView titleTv = new TextView(this);
        titleTv.setText(titleText);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        titleTv.setTextColor(mTextPrimary);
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

        RadioDotView radio = new RadioDotView(this);
        row.addView(radio, new LinearLayout.LayoutParams(dp(22), dp(22)));

        mCornerRows.add(new RowHolder(key, titleText, radio));
        row.setOnClickListener(listener);
        mCornerContainer.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void selectCornerAction(String action, String label) {
        if (!mWorldReadableActive) {
            Toast.makeText(this,
                    mZh ? "请先在 LSPosed 中启用 CoolCOS 并重新打开" : "Enable CoolCOS in LSPosed first",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        String normalized = WpLockLogic.normalizeCornerAction(action);
        if (normalized.equals(mCornerAction)) {
            return;
        }
        mCornerAction = normalized;
        mPrefs.edit().putString(CoolCosPrefs.KEY_LOCK_CORNER_ACTION, normalized).commit();

        Intent notify = new Intent(CoolCosPrefs.ACTION_CONFIG_CHANGED);
        notify.setPackage(CoolCosPrefs.SYSTEMUI_PKG);
        sendBroadcast(notify);

        populateCornerList();
        Toast.makeText(this,
                mZh ? ("右下角快捷方式已设为：" + label) : ("Corner shortcut: " + label),
                Toast.LENGTH_SHORT).show();
    }

    private void showAppPickerDialog() {
        if (!mWorldReadableActive) {
            Toast.makeText(this,
                    mZh ? "请先在 LSPosed 中启用 CoolCOS 并重新打开" : "Enable CoolCOS in LSPosed first",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(12), dp(16), dp(8));

        final EditText search = new EditText(this);
        search.setHint(mZh ? "搜索应用名或包名..." : "Search apps...");
        search.setSingleLine(true);
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        search.setTextColor(mTextPrimary);
        search.setHintTextColor(mTextSecondary);
        root.addView(search, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final TextView loadingTv = new TextView(this);
        loadingTv.setText(mZh ? "正在读取已安装应用..." : "Loading installed apps...");
        loadingTv.setTextColor(mTextSecondary);
        loadingTv.setPadding(dp(4), dp(16), dp(4), dp(16));
        root.addView(loadingTv);

        final ListView listView = new ListView(this);
        listView.setDividerHeight(Math.max(1, Math.round(mDensity * 0.5f)));
        listView.setVisibility(View.GONE);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(380));
        listLp.topMargin = dp(8);
        root.addView(listView, listLp);

        final List<AppEntry> filtered = new ArrayList<>();
        final BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() { return filtered.size(); }
            @Override public AppEntry getItem(int pos) { return filtered.get(pos); }
            @Override public long getItemId(int pos) { return pos; }

            @Override
            public View getView(int pos, View convertView, ViewGroup parent) {
                LinearLayout row;
                ImageView iv;
                TextView tvName;
                TextView tvPkg;
                if (convertView instanceof LinearLayout && convertView.getTag() instanceof View[]) {
                    row = (LinearLayout) convertView;
                    View[] views = (View[]) convertView.getTag();
                    iv = (ImageView) views[0];
                    tvName = (TextView) views[1];
                    tvPkg = (TextView) views[2];
                } else {
                    row = new LinearLayout(MainActivity.this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(4), dp(10), dp(4), dp(10));

                    iv = new ImageView(MainActivity.this);
                    iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(34), dp(34));
                    ilp.rightMargin = dp(12);
                    row.addView(iv, ilp);

                    LinearLayout col = new LinearLayout(MainActivity.this);
                    col.setOrientation(LinearLayout.VERTICAL);
                    tvName = new TextView(MainActivity.this);
                    tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
                    tvName.setTextColor(mTextPrimary);
                    tvName.setSingleLine(true);
                    tvName.setEllipsize(TextUtils.TruncateAt.END);
                    col.addView(tvName);

                    tvPkg = new TextView(MainActivity.this);
                    tvPkg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                    tvPkg.setTextColor(mTextSecondary);
                    tvPkg.setSingleLine(true);
                    tvPkg.setEllipsize(TextUtils.TruncateAt.END);
                    col.addView(tvPkg);

                    row.addView(col, new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    row.setTag(new View[]{iv, tvName, tvPkg});
                }
                AppEntry e = filtered.get(pos);
                iv.setImageDrawable(e.icon);
                tvName.setText(e.label);
                tvPkg.setText(e.pkg);
                return row;
            }
        };
        listView.setAdapter(adapter);

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(mZh ? "选择右下角应用" : "Choose Corner App")
                .setView(root)
                .setNegativeButton(mZh ? "取消" : "Cancel", null)
                .create();

        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < filtered.size()) {
                    AppEntry chosen = filtered.get(position);
                    dialog.dismiss();
                    selectCornerAction(WpLockLogic.CORNER_PKG_PREFIX + chosen.pkg, chosen.label);
                }
            }
        });

        final Runnable applyFilter = new Runnable() {
            @Override
            public void run() {
                List<AppEntry> all = mCachedApps;
                if (all == null) return;
                String q = search.getText() != null
                        ? search.getText().toString().trim().toLowerCase(Locale.ROOT) : "";
                filtered.clear();
                for (int i = 0; i < all.size(); i++) {
                    AppEntry e = all.get(i);
                    if (q.isEmpty() || e.searchKey.contains(q)) {
                        filtered.add(e);
                    }
                }
                adapter.notifyDataSetChanged();
            }
        };

        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { applyFilter.run(); }
            @Override public void afterTextChanged(Editable s) {}
        });

        dialog.show();

        if (mCachedApps != null) {
            loadingTv.setVisibility(View.GONE);
            listView.setVisibility(View.VISIBLE);
            applyFilter.run();
        } else {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    final List<AppEntry> loaded = loadLaunchableApps();
                    mCachedApps = loaded;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing() || !dialog.isShowing()) return;
                            loadingTv.setVisibility(View.GONE);
                            listView.setVisibility(View.VISIBLE);
                            applyFilter.run();
                        }
                    });
                }
            }, "CoolCosAppLoader").start();
        }
    }

    private List<AppEntry> loadLaunchableApps() {
        PackageManager pm = getPackageManager();
        Intent query = new Intent(Intent.ACTION_MAIN);
        query.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> infos = pm.queryIntentActivities(query, 0);
        Map<String, AppEntry> dedup = new LinkedHashMap<>();
        if (infos != null) {
            for (int i = 0; i < infos.size(); i++) {
                ResolveInfo ri = infos.get(i);
                if (ri == null || ri.activityInfo == null || ri.activityInfo.applicationInfo == null) {
                    continue;
                }
                ApplicationInfo ai = ri.activityInfo.applicationInfo;
                String pkg = ai.packageName;
                if (pkg == null || pkg.isEmpty() || dedup.containsKey(pkg)) continue;
                CharSequence cs = pm.getApplicationLabel(ai);
                String label = cs != null ? cs.toString().trim() : pkg;
                if (label.isEmpty()) label = pkg;
                Drawable icon = null;
                try {
                    icon = pm.getApplicationIcon(ai);
                } catch (Throwable ignored) {
                }
                dedup.put(pkg, new AppEntry(pkg, label, icon));
            }
        }
        List<AppEntry> result = new ArrayList<>(dedup.values());
        Collections.sort(result, new Comparator<AppEntry>() {
            @Override
            public int compare(AppEntry a, AppEntry b) {
                return a.label.toLowerCase(Locale.ROOT).compareTo(b.label.toLowerCase(Locale.ROOT));
            }
        });
        return result;
    }

    private String resolveAppLabel(String pkg) {
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence cs = pm.getApplicationLabel(ai);
            if (cs != null && cs.length() > 0) return cs.toString();
        } catch (Throwable ignored) {
        }
        return pkg;
    }

    private Drawable resolveAppIcon(String pkg) {
        try {
            return getPackageManager().getApplicationIcon(pkg);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void updateSelectionUi() {
        String currentPackLabel = mZh ? "系统默认" : "System Default";
        for (int i = 0; i < mRows.size(); i++) {
            RowHolder r = mRows.get(i);
            boolean checked = r.key.equals(mSelectedPkg);
            r.radio.setChecked(checked);
            if (checked) {
                currentPackLabel = r.label;
            }
        }
        String customPkg = WpLockLogic.cornerTargetPackage(mCornerAction);
        String cornerSummary = mZh ? "相机" : "Camera";
        for (int i = 0; i < mCornerRows.size(); i++) {
            RowHolder r = mCornerRows.get(i);
            boolean checked = WpLockLogic.CORNER_PKG_PREFIX.equals(r.key)
                    ? (customPkg != null)
                    : r.key.equals(mCornerAction);
            r.radio.setChecked(checked);
            if (checked) {
                cornerSummary = customPkg != null ? resolveAppLabel(customPkg) : r.label;
            }
        }
        mFooterText.setText(mZh
                ? ("当前图标包：" + currentPackLabel + " · 右下角：" + cornerSummary + " · 即时生效")
                : ("Icons: " + currentPackLabel + " · Corner: " + cornerSummary + " · live"));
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

    /** Crisp glyph badge for built-in corner shortcut rows (camera / flashlight / app / hidden). */
    private final class CornerGlyphBadgeView extends View {
        static final int KIND_CAMERA = 1;
        static final int KIND_FLASHLIGHT = 2;
        static final int KIND_APP = 3;
        static final int KIND_NONE = 4;

        private final int mKind;
        private final Paint mBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();
        private final RectF mRect = new RectF();

        CornerGlyphBadgeView(Context ctx, int kind) {
            super(ctx);
            mKind = kind;
            mBg.setColor(mNight ? 0xFF26262C : 0xFFE6E6EC);
            mStroke.setStyle(Paint.Style.STROKE);
            mStroke.setStrokeWidth(1.6f * mDensity);
            mStroke.setColor(kind == KIND_NONE ? mTextSecondary : mTextPrimary);
            mStroke.setStrokeCap(Paint.Cap.ROUND);
            mStroke.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float r = 10f * mDensity;
            canvas.drawRoundRect(0, 0, w, h, r, r, mBg);
            float cx = w * 0.5f;
            float cy = h * 0.5f;
            switch (mKind) {
                case KIND_CAMERA: {
                    float bw = 8.5f * mDensity;
                    float bh = 5.8f * mDensity;
                    mRect.set(cx - bw, cy - bh + 1.2f * mDensity, cx + bw, cy + bh + 1.2f * mDensity);
                    canvas.drawRoundRect(mRect, 1.5f * mDensity, 1.5f * mDensity, mStroke);
                    mPath.reset();
                    mPath.moveTo(cx - 3.6f * mDensity, mRect.top);
                    mPath.lineTo(cx - 2.4f * mDensity, mRect.top - 2.4f * mDensity);
                    mPath.lineTo(cx + 2.4f * mDensity, mRect.top - 2.4f * mDensity);
                    mPath.lineTo(cx + 3.6f * mDensity, mRect.top);
                    canvas.drawPath(mPath, mStroke);
                    canvas.drawCircle(cx, mRect.centerY(), 3.0f * mDensity, mStroke);
                    break;
                }
                case KIND_FLASHLIGHT: {
                    float headW = 5.5f * mDensity;
                    float bodyW = 2.8f * mDensity;
                    mPath.reset();
                    mPath.moveTo(cx - headW, cy - 7.5f * mDensity);
                    mPath.lineTo(cx + headW, cy - 7.5f * mDensity);
                    mPath.lineTo(cx + bodyW, cy - 2.2f * mDensity);
                    mPath.lineTo(cx + bodyW, cy + 8.0f * mDensity);
                    mPath.lineTo(cx - bodyW, cy + 8.0f * mDensity);
                    mPath.lineTo(cx - bodyW, cy - 2.2f * mDensity);
                    mPath.close();
                    canvas.drawPath(mPath, mStroke);
                    canvas.drawLine(cx, cy + 0.8f * mDensity, cx, cy + 3.4f * mDensity, mStroke);
                    break;
                }
                case KIND_APP: {
                    float s = 7.0f * mDensity;
                    float g = 2.5f * mDensity;
                    canvas.drawRect(cx - s, cy - s, cx - g * 0.5f, cy - g * 0.5f, mStroke);
                    canvas.drawRect(cx + g * 0.5f, cy - s, cx + s, cy - g * 0.5f, mStroke);
                    canvas.drawRect(cx - s, cy + g * 0.5f, cx - g * 0.5f, cy + s, mStroke);
                    canvas.drawRect(cx + g * 0.5f, cy + g * 0.5f, cx + s, cy + s, mStroke);
                    break;
                }
                case KIND_NONE: {
                    float rad = 7.5f * mDensity;
                    canvas.drawCircle(cx, cy, rad, mStroke);
                    float d = rad * 0.68f;
                    canvas.drawLine(cx - d, cy - d, cx + d, cy + d, mStroke);
                    break;
                }
                default:
                    break;
            }
        }
    }
}
