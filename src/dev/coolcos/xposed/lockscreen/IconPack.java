package dev.coolcos.xposed.lockscreen;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.content.res.XmlResourceParser;
import android.graphics.drawable.Drawable;
import android.provider.MediaStore;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.BufferedInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Discovers installed ADW/Nova icon packs and resolves app/camera drawables from appfilter.xml.
 * Filters entries to installed packages during streaming parse so large packs (e.g. Arcticons
 * with 76k+ lines) occupy only a few KB in SystemUI memory.
 */
public final class IconPack {
    private static final String[] THEME_ACTIONS = new String[]{
            "org.adw.launcher.THEMES",
            "com.novalauncher.THEME",
            "com.anddoes.launcher.THEME",
            "com.gau.go.launcherex.theme"
    };

    public static final class PackInfo {
        public final String packageName;
        public final String label;
        public final Drawable icon;

        PackInfo(String packageName, String label, Drawable icon) {
            this.packageName = packageName;
            this.label = label;
            this.icon = icon;
        }
    }

    private final String mPackPkg;
    private final Resources mRes;
    private final Map<String, String> mMap;
    private final ConcurrentHashMap<String, Integer> mDrawableIds = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> mLaunchClasses = new ConcurrentHashMap<>();

    private IconPack(String packPkg, Resources res, Map<String, String> map) {
        mPackPkg = packPkg;
        mRes = res;
        mMap = map;
    }

    public String getPackageName() {
        return mPackPkg;
    }

    public int getMappedCount() {
        return mMap.size();
    }

    /** Returns all installed icon packs sorted by display label. */
    public static List<PackInfo> discoverInstalled(Context ctx) {
        if (ctx == null) {
            return Collections.emptyList();
        }
        PackageManager pm = ctx.getPackageManager();
        Map<String, PackInfo> found = new LinkedHashMap<>();
        for (String action : THEME_ACTIONS) {
            try {
                List<ResolveInfo> list = pm.queryIntentActivities(new Intent(action), 0);
                if (list == null) continue;
                for (ResolveInfo ri : list) {
                    if (ri == null || ri.activityInfo == null || ri.activityInfo.applicationInfo == null) {
                        continue;
                    }
                    ApplicationInfo ai = ri.activityInfo.applicationInfo;
                    String pkg = ai.packageName;
                    if (pkg == null || pkg.isEmpty() || found.containsKey(pkg)) {
                        continue;
                    }
                    CharSequence labelCs = pm.getApplicationLabel(ai);
                    String label = labelCs != null ? labelCs.toString().trim() : pkg;
                    if (label.isEmpty()) {
                        label = pkg;
                    }
                    Drawable icon = null;
                    try {
                        icon = pm.getApplicationIcon(ai);
                    } catch (Throwable ignored) {
                    }
                    found.put(pkg, new PackInfo(pkg, label, icon));
                }
            } catch (Throwable ignored) {
            }
        }
        List<PackInfo> result = new ArrayList<>(found.values());
        Collections.sort(result, new Comparator<PackInfo>() {
            @Override
            public int compare(PackInfo a, PackInfo b) {
                return a.label.toLowerCase(Locale.ROOT).compareTo(b.label.toLowerCase(Locale.ROOT));
            }
        });
        return result;
    }

    /** Loads and parses appfilter.xml on a background thread, retaining only installed packages + aliases. */
    public static IconPack load(Context ctx, String packPkg) {
        if (ctx == null || packPkg == null || packPkg.isEmpty()) {
            return null;
        }
        PackageManager pm = ctx.getPackageManager();
        Resources res;
        try {
            res = pm.getResourcesForApplication(packPkg);
        } catch (Throwable ignored) {
            return null;
        }

        Set<String> installed = collectInstalledPackages(pm);
        Map<String, String> map = new HashMap<>();
        if (!parseAppfilter(res, packPkg, installed, map)) {
            return null;
        }
        return new IconPack(packPkg, res, map);
    }

    /** Resolves an icon drawable for {@code appPkg}, or null if not covered by this pack. */
    public Drawable loadForPackage(Context ctx, String appPkg, int densityDpi) {
        if (ctx == null || appPkg == null || appPkg.isEmpty()) {
            return null;
        }
        String launchCls = resolveLaunchClass(ctx.getPackageManager(), appPkg);
        String name = WpLockLogic.resolveIconDrawableName(mMap, appPkg, launchCls, null);
        return drawableByName(name, densityDpi);
    }

    /** Resolves the lock screen camera shortcut icon from this pack, or null to keep built-in glyph. */
    public Drawable loadForCamera(Context ctx, int densityDpi) {
        if (ctx == null) {
            return null;
        }
        ComponentName cam = resolveCameraComponent(ctx.getPackageManager());
        String pkg = cam != null ? cam.getPackageName() : null;
        String cls = cam != null ? cam.getClassName() : null;
        String name = WpLockLogic.resolveIconDrawableName(mMap, pkg, cls, ":CAMERA");
        return drawableByName(name, densityDpi);
    }

    private Drawable drawableByName(String name, int densityDpi) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        Integer cached = mDrawableIds.get(name);
        int id;
        if (cached != null) {
            id = cached;
        } else {
            id = mRes.getIdentifier(name, "drawable", mPackPkg);
            mDrawableIds.put(name, id);
        }
        if (id == 0) {
            return null;
        }
        try {
            return mRes.getDrawableForDensity(id, densityDpi, null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private String resolveLaunchClass(PackageManager pm, String appPkg) {
        String cached = mLaunchClasses.get(appPkg);
        if (cached != null) {
            return cached;
        }
        String cls = "";
        try {
            Intent launch = pm.getLaunchIntentForPackage(appPkg);
            if (launch != null && launch.getComponent() != null) {
                cls = launch.getComponent().getClassName();
                if (cls == null) cls = "";
            }
        } catch (Throwable ignored) {
        }
        mLaunchClasses.put(appPkg, cls);
        return cls;
    }

    private static ComponentName resolveCameraComponent(PackageManager pm) {
        String[] actions = new String[]{
                MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE,
                MediaStore.ACTION_IMAGE_CAPTURE
        };
        for (String action : actions) {
            try {
                List<ResolveInfo> list = pm.queryIntentActivities(
                        new Intent(action), PackageManager.MATCH_SYSTEM_ONLY);
                if (list == null || list.isEmpty()) {
                    list = pm.queryIntentActivities(new Intent(action), 0);
                }
                if (list != null) {
                    for (ResolveInfo ri : list) {
                        if (ri == null || ri.activityInfo == null) continue;
                        String pkg = ri.activityInfo.packageName;
                        String cls = ri.activityInfo.name;
                        if (pkg != null && !"android".equals(pkg) && cls != null) {
                            return new ComponentName(pkg, cls);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Set<String> collectInstalledPackages(PackageManager pm) {
        try {
            List<ApplicationInfo> apps = pm.getInstalledApplications(0);
            if (apps == null || apps.isEmpty()) {
                return null;
            }
            Set<String> set = new HashSet<>(apps.size() * 2);
            for (int i = 0; i < apps.size(); i++) {
                String pkg = apps.get(i).packageName;
                if (pkg != null && !pkg.isEmpty()) {
                    set.add(pkg);
                }
            }
            return set;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean parseAppfilter(
            Resources res,
            String packPkg,
            Set<String> allowedPackages,
            Map<String, String> into) {
        // 1. Compiled res/xml/appfilter.xml
        int xmlId = res.getIdentifier("appfilter", "xml", packPkg);
        if (xmlId != 0) {
            try (XmlResourceParser parser = res.getXml(xmlId)) {
                readPullParser(parser, allowedPackages, into);
                return true;
            } catch (Throwable ignored) {
            }
        }
        // 2. Plain assets/appfilter.xml (used by Arcticons, Whicons, most CandyBar packs)
        try (InputStream in = new BufferedInputStream(res.getAssets().open("appfilter.xml"), 16384)) {
            XmlPullParser parser = Xml.newPullParser();
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
            parser.setInput(in, "UTF-8");
            readPullParser(parser, allowedPackages, into);
            return true;
        } catch (Throwable ignored) {
        }
        // 3. Fallback res/raw/appfilter.xml
        int rawId = res.getIdentifier("appfilter", "raw", packPkg);
        if (rawId != 0) {
            try (InputStream in = new BufferedInputStream(res.openRawResource(rawId), 16384)) {
                XmlPullParser parser = Xml.newPullParser();
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
                parser.setInput(in, "UTF-8");
                readPullParser(parser, allowedPackages, into);
                return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static void readPullParser(
            XmlPullParser parser,
            Set<String> allowedPackages,
            Map<String, String> into) throws Exception {
        int event = parser.getEventType();
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && "item".equals(parser.getName())) {
                String comp = parser.getAttributeValue(null, "component");
                String drawable = parser.getAttributeValue(null, "drawable");
                WpLockLogic.putAppfilterEntry(into, allowedPackages, comp, drawable);
            }
            event = parser.next();
        }
    }
}
