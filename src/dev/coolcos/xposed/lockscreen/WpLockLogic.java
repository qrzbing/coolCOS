package dev.coolcos.xposed.lockscreen;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure formatting, notification ranking, and gesture threshold logic for WM10 lock screen.
 * Kept free of Android runtime dependencies so it can be verified directly on the host JVM.
 */
public final class WpLockLogic {
    /** Exact OnePlus red extracted from KeyguardClockBase CustomizedTextView. */
    static final int ONEPLUS_RED = 0xFFE62F2F;
    static final int MAX_QUICK_STATUS = 5;
    public static final String CORNER_CAMERA = "@camera";
    public static final String CORNER_FLASHLIGHT = "@flashlight";
    public static final String CORNER_NONE = "@none";
    public static final String CORNER_PKG_PREFIX = "pkg:";

    private static final Pattern LEADING_COUNT_PATTERN = Pattern.compile(
            "^\\s*[\\[【(（](\\d{1,4})(\\+?)\\s*(?:条(?:新消息|未读消息|消息|未读)?|條(?:新訊息|未讀訊息|訊息|未讀)?|new messages?|unread messages?|msgs?|messages?)[\\]】)）]",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SUMMARY_COUNT_PATTERN = Pattern.compile(
            "(\\d{1,4})(\\+?)\\s*(?:条新消息|条未读消息|条未读|條新訊息|條未讀訊息|條未讀|new messages?|unread messages?)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SENT_SUMMARY_COUNT_PATTERN = Pattern.compile(
            "(?:发来|發來|共有|共|还有|還有)\\s*(\\d{1,4})(\\+?)\\s*(?:条|條)(?:新?消息|新?訊息|未读|未讀)");
    private static final Pattern TITLE_COUNT_PATTERN = Pattern.compile(
            "\\s*[\\[【(（](\\d{1,4})(\\+?)\\s*(?:条(?:新消息|未读消息|消息|未读)?|條(?:新訊息|未讀訊息|訊息|未讀)?|new messages?|unread messages?|msgs?|messages?)[\\]】)）]\\s*$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern META_COUNT_PATTERN = Pattern.compile(
            "(\\d{1,4})(\\+?)\\s*(?:条新消息|条未读消息|条消息|条未读|條新訊息|條未讀訊息|條訊息|條未讀|new messages?|unread messages?|messages?|msgs?)",
            Pattern.CASE_INSENSITIVE);

    private WpLockLogic() {}

    static final class RawNotif {
        final String pkg;
        final String title;
        final String text;
        final long postTime;
        final int count;
        final boolean ongoing;
        final boolean groupSummary;
        final Object iconPayload;
        final boolean fromIconPack;

        RawNotif(String pkg, String title, String text, long postTime, int count,
                 boolean ongoing, boolean groupSummary, Object iconPayload) {
            this(pkg, title, text, postTime, count, ongoing, groupSummary, iconPayload, false);
        }

        RawNotif(String pkg, String title, String text, long postTime, int count,
                 boolean ongoing, boolean groupSummary, Object iconPayload, boolean fromIconPack) {
            this.pkg = pkg;
            this.title = title;
            this.text = text;
            this.postTime = postTime;
            this.count = Math.max(1, count);
            this.ongoing = ongoing;
            this.groupSummary = groupSummary;
            this.iconPayload = iconPayload;
            this.fromIconPack = fromIconPack;
        }
    }

    static final class QuickBadge {
        final String pkg;
        final int count;
        final long latestTime;
        final Object iconPayload;
        final boolean fromIconPack;

        QuickBadge(String pkg, int count, long latestTime, Object iconPayload, boolean fromIconPack) {
            this.pkg = pkg;
            this.count = count;
            this.latestTime = latestTime;
            this.iconPayload = iconPayload;
            this.fromIconPack = fromIconPack;
        }
    }

    static final class DetailedStatus {
        final String line1;
        final String line2;

        DetailedStatus(String line1, String line2) {
            this.line1 = line1 == null ? "" : line1;
            this.line2 = line2 == null ? "" : line2;
        }

        boolean isEmpty() {
            return line1.isEmpty() && line2.isEmpty();
        }
    }

    /** Formats time text matching WM10 clock (24h: HH:mm, 12h: h:mm without leading zero). */
    static String formatClockText(Date now, boolean is24Hour) {
        SimpleDateFormat fmt = new SimpleDateFormat(is24Hour ? "HH:mm" : "h:mm", Locale.US);
        return fmt.format(now);
    }

    /**
     * Returns indices of '1' digits inside the HOUR portion (before ':') to color in OnePlus red,
     * matching ColorOS OnePlus clock behavior where minute '1's stay white.
     */
    static List<Integer> onePlusRedDigitIndices(String clockText) {
        List<Integer> indices = new ArrayList<>();
        if (clockText == null) {
            return indices;
        }
        int colon = clockText.indexOf(':');
        int limit = colon >= 0 ? colon : clockText.length();
        for (int i = 0; i < limit; i++) {
            if (clockText.charAt(i) == '1') {
                indices.add(i);
            }
        }
        return indices;
    }

    /** Formats single-line WM10 lock screen date for Chinese or English/default locales. */
    static String formatWm10Date(Date now, Locale locale) {
        Locale loc = locale != null ? locale : Locale.getDefault();
        String lang = loc.getLanguage();
        if ("zh".equals(lang)) {
            return new SimpleDateFormat("M月d日 EEEE", loc).format(now);
        }
        return new SimpleDateFormat("EEEE, MMMM d", loc).format(now);
    }

    static boolean isIgnoredQuickStatusPkg(String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return true;
        }
        return "android".equals(pkg)
                || "com.android.systemui".equals(pkg)
                || "com.oplus.battery".equals(pkg);
    }

    /**
     * Aggregates active alert notifications per app, sorted by most recent postTime, capped to 5.
     */
    static List<QuickBadge> buildQuickBadges(List<RawNotif> notifs) {
        if (notifs == null || notifs.isEmpty()) {
            return Collections.emptyList();
        }
        Map<String, QuickBadge> byPkg = new LinkedHashMap<>();
        for (RawNotif n : notifs) {
            if (n == null || n.ongoing || n.groupSummary || isIgnoredQuickStatusPkg(n.pkg)) {
                continue;
            }
            boolean hasText = (n.title != null && !n.title.trim().isEmpty())
                    || (n.text != null && !n.text.trim().isEmpty());
            if (!hasText) {
                continue;
            }
            QuickBadge prev = byPkg.get(n.pkg);
            if (prev == null) {
                byPkg.put(n.pkg, new QuickBadge(n.pkg, n.count, n.postTime, n.iconPayload, n.fromIconPack));
            } else {
                int mergedCount = prev.count + n.count;
                long latest = Math.max(prev.latestTime, n.postTime);
                boolean useNew = n.postTime >= prev.latestTime && n.iconPayload != null;
                Object icon = useNew ? n.iconPayload : prev.iconPayload;
                boolean fromPack = useNew ? n.fromIconPack : prev.fromIconPack;
                byPkg.put(n.pkg, new QuickBadge(n.pkg, mergedCount, latest, icon, fromPack));
            }
        }
        List<QuickBadge> result = new ArrayList<>(byPkg.values());
        Collections.sort(result, new Comparator<QuickBadge>() {
            @Override
            public int compare(QuickBadge a, QuickBadge b) {
                return Long.compare(b.latestTime, a.latestTime);
            }
        });
        if (result.size() > MAX_QUICK_STATUS) {
            return new ArrayList<>(result.subList(0, MAX_QUICK_STATUS));
        }
        return result;
    }

    /**
     * Chooses the single WM10 detailed status slot: latest alert notification preview,
     * falling back to charging info, then next alarm.
     */
    static DetailedStatus buildDetailedStatus(
            List<RawNotif> notifs,
            boolean charging,
            int batteryPct,
            String nextAlarmText,
            boolean zhLocale) {
        RawNotif latest = null;
        if (notifs != null) {
            for (RawNotif n : notifs) {
                if (n == null || n.ongoing || n.groupSummary || isIgnoredQuickStatusPkg(n.pkg)) {
                    continue;
                }
                boolean hasText = (n.title != null && !n.title.trim().isEmpty())
                        || (n.text != null && !n.text.trim().isEmpty());
                if (!hasText) {
                    continue;
                }
                if (latest == null || n.postTime > latest.postTime) {
                    latest = n;
                }
            }
        }
        if (latest != null) {
            String l1 = latest.title != null ? latest.title.trim() : "";
            String l2 = latest.text != null ? latest.text.trim() : "";
            if (l1.isEmpty()) {
                l1 = l2;
                l2 = "";
            }
            return new DetailedStatus(l1, l2);
        }
        if (charging && batteryPct >= 0) {
            if (batteryPct >= 100) {
                return new DetailedStatus(zhLocale ? "已充满" : "Fully charged", "100%");
            }
            return new DetailedStatus(
                    zhLocale ? ("正在充电 · " + batteryPct + "%") : ("Charging · " + batteryPct + "%"),
                    "");
        }
        if (nextAlarmText != null && !nextAlarmText.trim().isEmpty()) {
            return new DetailedStatus(
                    zhLocale ? "下个闹钟" : "Next alarm",
                    nextAlarmText.trim());
        }
        return new DetailedStatus("", "");
    }

    /**
     * Decides whether releasing an upward curtain drag should dismiss the lock screen.
     * dy is negative when dragging upward; velocityY is negative (px/s) when flinging upward.
     */
    static boolean shouldDismissOnRelease(float dyPx, float velocityYPxPerSec, int viewHeightPx, float density) {
        if (viewHeightPx <= 0) {
            return false;
        }
        float draggedUp = -dyPx;
        float minDrag = viewHeightPx * 0.14f;
        float minFlingDrag = 32f * density;
        float flingThreshold = -750f * density;
        return draggedUp >= minDrag || (draggedUp >= minFlingDrag && velocityYPxPerSec <= flingThreshold);
    }

    /**
     * True when (x, y) falls inside OnePlus 12 optical under-display fingerprint sensor hit circle.
     */
    static boolean isInsideUdfpsZone(float x, float y, int width, int height,
                                     float centerMarginBottomPx, float radiusPx) {
        if (width <= 0 || height <= 0 || radiusPx <= 0f) {
            return false;
        }
        float cx = width * 0.5f;
        float cy = height - centerMarginBottomPx;
        float dx = x - cx;
        float dy = y - cy;
        return (dx * dx + dy * dy) <= (radiusPx * radiusPx);
    }

    /**
     * Converts either a standard transparent Android monochrome notification icon OR an opaque
     * colored app icon (e.g. ColorOS WeChat green-bg / QQ white-bg) into a crisp white silhouette.
     * Mutates {@code pixels} in place; returns true if enough visible foreground pixels remain.
     */
    static boolean extractMonochromePixels(int[] pixels, int width, int height) {
        if (pixels == null || width <= 0 || height <= 0 || pixels.length < width * height) {
            return false;
        }
        int total = width * height;
        int transparentCount = 0;
        int coloredOpaqueCount = 0;
        for (int i = 0; i < total; i++) {
            int p = pixels[i];
            int a = (p >>> 24) & 0xFF;
            if (a < 32) {
                transparentCount++;
            } else {
                int r = (p >>> 16) & 0xFF;
                int g = (p >>> 8) & 0xFF;
                int b = p & 0xFF;
                int spread = Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b));
                if (spread > 28) {
                    coloredOpaqueCount++;
                }
            }
        }

        // Standard Android alpha-mask icon: transparent background and mostly monochrome pixels.
        int opaqueCount = total - transparentCount;
        boolean mostlyTransparentBg = transparentCount > total * 0.25f;
        boolean lowChroma = opaqueCount == 0 || coloredOpaqueCount < opaqueCount * 0.25f;
        if (mostlyTransparentBg && lowChroma) {
            // Still check whether the icon is an opaque white rounded square (like QQ on ColorOS).
            int innerInsetX = Math.max(1, width / 6);
            int innerInsetY = Math.max(1, height / 6);
            int borderDark = 0;
            int borderBright = 0;
            int centerDark = 0;
            int centerSamples = 0;
            for (int y = innerInsetY; y < height - innerInsetY; y++) {
                for (int x = innerInsetX; x < width - innerInsetX; x++) {
                    int p = pixels[y * width + x];
                    int a = (p >>> 24) & 0xFF;
                    if (a < 32) continue;
                    int lum = (((p >>> 16) & 0xFF) * 77 + ((p >>> 8) & 0xFF) * 150 + (p & 0xFF) * 29) >>> 8;
                    boolean onRing = (x == innerInsetX || x == width - innerInsetX - 1
                            || y == innerInsetY || y == height - innerInsetY - 1);
                    if (onRing) {
                        if (lum > 180) borderBright++;
                        else borderDark++;
                    } else {
                        centerSamples++;
                        if (lum < 120) centerDark++;
                    }
                }
            }
            boolean looksLikeWhiteCardWithDarkGlyph = borderBright > (borderBright + borderDark) * 0.7f
                    && centerSamples > 0 && centerDark > centerSamples * 0.08f;
            if (!looksLikeWhiteCardWithDarkGlyph) {
                for (int i = 0; i < total; i++) {
                    int a = (pixels[i] >>> 24) & 0xFF;
                    pixels[i] = (a << 24) | 0x00FFFFFF;
                }
                return opaqueCount > total * 0.02f;
            }
        }

        // Colored/opaque card icon (e.g. WeChat green square, QQ white square): find dominant
        // background color on an inset ring (skipping rounded-corner transparent pixels) and punch it out.
        int insetX = Math.max(1, Math.round(width * 0.16f));
        int insetY = Math.max(1, Math.round(height * 0.16f));
        int[] bucketCount = new int[4096]; // 4-bit quantized RGB
        int[] bucketR = new int[4096];
        int[] bucketG = new int[4096];
        int[] bucketB = new int[4096];
        int bestBucket = -1;
        int bestCount = 0;
        for (int y = insetY; y < height - insetY; y++) {
            for (int x = insetX; x < width - insetX; x++) {
                boolean onRing = (x <= insetX + 1 || x >= width - insetX - 2
                        || y <= insetY + 1 || y >= height - insetY - 2);
                if (!onRing) continue;
                int p = pixels[y * width + x];
                int a = (p >>> 24) & 0xFF;
                if (a < 180) continue;
                int r = (p >>> 16) & 0xFF;
                int g = (p >>> 8) & 0xFF;
                int b = p & 0xFF;
                int key = ((r >>> 4) << 8) | ((g >>> 4) << 4) | (b >>> 4);
                bucketCount[key]++;
                bucketR[key] += r;
                bucketG[key] += g;
                bucketB[key] += b;
                if (bucketCount[key] > bestCount) {
                    bestCount = bucketCount[key];
                    bestBucket = key;
                }
            }
        }
        if (bestBucket < 0 || bestCount == 0) {
            for (int i = 0; i < total; i++) {
                int a = (pixels[i] >>> 24) & 0xFF;
                pixels[i] = (a << 24) | 0x00FFFFFF;
            }
            return opaqueCount > total * 0.02f;
        }

        int bgR = bucketR[bestBucket] / bestCount;
        int bgG = bucketG[bestBucket] / bestCount;
        int bgB = bucketB[bestBucket] / bestCount;

        int kept = 0;
        for (int i = 0; i < total; i++) {
            int p = pixels[i];
            int a = (p >>> 24) & 0xFF;
            if (a < 32) {
                pixels[i] = 0;
                continue;
            }
            int dr = ((p >>> 16) & 0xFF) - bgR;
            int dg = ((p >>> 8) & 0xFF) - bgG;
            int db = (p & 0xFF) - bgB;
            double dist = Math.sqrt(dr * dr + dg * dg + db * db);
            int outA;
            if (dist <= 30.0) {
                outA = 0;
            } else if (dist >= 78.0) {
                outA = a;
            } else {
                outA = (int) Math.round(a * ((dist - 30.0) / 48.0));
            }
            if (outA > 64) {
                kept++;
            }
            pixels[i] = (outA << 24) | 0x00FFFFFF;
        }
        return kept >= total * 0.025f;
    }

    /**
     * Parses an ADW/Nova appfilter component attribute into {pkgOrAlias, fullClassName}.
     * Handles both {@code ComponentInfo{pkg/cls}} (expanding leading '.' class names)
     * and generic aliases such as {@code :CAMERA}.
     */
    static String[] parseAppfilterComponent(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return null;
        }
        if (s.charAt(0) == ':') {
            return new String[]{s, ""};
        }
        if (s.startsWith("ComponentInfo{")) {
            s = s.substring("ComponentInfo{".length());
        }
        if (s.endsWith("}")) {
            s = s.substring(0, s.length() - 1);
        }
        int slash = s.indexOf('/');
        if (slash <= 0 || slash >= s.length() - 1) {
            return null;
        }
        String pkg = s.substring(0, slash).trim();
        String cls = s.substring(slash + 1).trim();
        if (pkg.isEmpty() || cls.isEmpty()) {
            return null;
        }
        if (cls.charAt(0) == '.') {
            cls = pkg + cls;
        }
        return new String[]{pkg, cls};
    }

    /**
     * Inserts one parsed appfilter mapping into {@code into}, skipping packages outside
     * {@code allowedPackages} (when non-null) so huge icon packs stay tiny in SystemUI RAM.
     */
    static void putAppfilterEntry(
            Map<String, String> into,
            java.util.Set<String> allowedPackages,
            String componentAttr,
            String drawableAttr) {
        if (into == null || drawableAttr == null) {
            return;
        }
        String drawable = drawableAttr.trim();
        if (drawable.isEmpty()) {
            return;
        }
        String[] parsed = parseAppfilterComponent(componentAttr);
        if (parsed == null) {
            return;
        }
        String pkg = parsed[0];
        String cls = parsed[1];
        if (pkg.charAt(0) == ':') {
            if (!into.containsKey(pkg)) {
                into.put(pkg, drawable);
            }
            return;
        }
        if (allowedPackages != null && !allowedPackages.contains(pkg)) {
            return;
        }
        String compKey = pkg + "/" + cls;
        if (!into.containsKey(compKey)) {
            into.put(compKey, drawable);
        }
        if (!into.containsKey(pkg)) {
            into.put(pkg, drawable);
        }
    }

    /** Resolves drawable name by exact launcher component, then package, then optional generic alias. */
    static String resolveIconDrawableName(
            Map<String, String> map,
            String pkg,
            String launchClassName,
            String fallbackAlias) {
        if (map == null || map.isEmpty()) {
            return null;
        }
        if (pkg != null && !pkg.isEmpty()) {
            if (launchClassName != null && !launchClassName.isEmpty()) {
                String normalizedCls = launchClassName.charAt(0) == '.'
                        ? (pkg + launchClassName) : launchClassName;
                String exact = map.get(pkg + "/" + normalizedCls);
                if (exact != null) {
                    return exact;
                }
            }
            String byPkg = map.get(pkg);
            if (byPkg != null) {
                return byPkg;
            }
        }
        if (fallbackAlias != null && !fallbackAlias.isEmpty()) {
            return map.get(fallbackAlias);
        }
        return null;
    }

    /** Normalizes the persisted corner shortcut preference value into a valid canonical token. */
    public static String normalizeCornerAction(String raw) {
        if (raw == null) {
            return CORNER_CAMERA;
        }
        String s = raw.trim();
        if (s.isEmpty() || CORNER_CAMERA.equals(s)) {
            return CORNER_CAMERA;
        }
        if (CORNER_FLASHLIGHT.equals(s)) {
            return CORNER_FLASHLIGHT;
        }
        if (CORNER_NONE.equals(s)) {
            return CORNER_NONE;
        }
        if (s.startsWith(CORNER_PKG_PREFIX)) {
            String pkg = s.substring(CORNER_PKG_PREFIX.length()).trim();
            if (!pkg.isEmpty()) {
                return CORNER_PKG_PREFIX + pkg;
            }
        }
        return CORNER_CAMERA;
    }

    /**
     * Extracts unread message count matching Omalauncher LiveTileNotifications: combines
     * Notification.number, structured MessagingStyle/InboxStyle counts, and collapsed
     * counters used by QQ/WeChat (e.g. "群名(4条新消息)", "[32条] 张三: ...", "2个联系人发来5条消息").
     */
    static int extractNotificationCount(
            int number,
            String title,
            String text,
            String[] extraMeta,
            String extraBody,
            int structuredCount) {
        int best = Math.max(number > 1 ? number : 1, structuredCount);
        String[] bodies = new String[]{text, extraBody};
        for (String body : bodies) {
            if (body == null || body.trim().isEmpty()) continue;
            best = Math.max(best, matchCount(LEADING_COUNT_PATTERN, body));
            best = Math.max(best, matchCount(SUMMARY_COUNT_PATTERN, body));
            best = Math.max(best, matchCount(SENT_SUMMARY_COUNT_PATTERN, body));
        }
        best = Math.max(best, matchMetaCount(title));
        if (extraMeta != null) {
            for (String meta : extraMeta) {
                best = Math.max(best, matchMetaCount(meta));
            }
        }
        return best;
    }

    private static int matchMetaCount(String meta) {
        if (meta == null || meta.trim().isEmpty()) {
            return 0;
        }
        int best = matchCount(TITLE_COUNT_PATTERN, meta);
        best = Math.max(best, matchCount(LEADING_COUNT_PATTERN, meta));
        best = Math.max(best, matchCount(META_COUNT_PATTERN, meta));
        return best;
    }

    private static int matchCount(Pattern pattern, String input) {
        Matcher m = pattern.matcher(input);
        if (!m.find()) {
            return 0;
        }
        try {
            int digits = Integer.parseInt(m.group(1));
            boolean hasPlus = "+".equals(m.group(2));
            int value = hasPlus ? Math.max(digits + 1, 100) : digits;
            return value >= 2 ? Math.min(value, 999) : 0;
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    /** Extracts the target package name for a custom app shortcut, or null for built-in actions. */
    public static String cornerTargetPackage(String raw) {
        String norm = normalizeCornerAction(raw);
        if (norm.startsWith(CORNER_PKG_PREFIX)) {
            return norm.substring(CORNER_PKG_PREFIX.length());
        }
        return null;
    }
}
