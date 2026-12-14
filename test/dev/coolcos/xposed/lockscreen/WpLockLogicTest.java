package dev.coolcos.xposed.lockscreen;

import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Host JVM assertions verifying pure WM10 lock screen logic. Run with `java -ea`. */
public final class WpLockLogicTest {
    public static void main(String[] args) {
        testOnePlusRedHourDigits();
        testDateFormatting();
        testQuickBadgesAggregation();
        testDetailedStatusPriority();
        testGestureAndUdfps();
        testMonochromeIconExtraction();
        testAppfilterParsingAndResolution();
        testCornerActionNormalization();
        testCollapsedNotificationCounting();
        System.out.println("WpLockLogicTest: ALL PASSED");
    }

    private static void testOnePlusRedHourDigits() {
        assert WpLockLogic.onePlusRedDigitIndices("13:05").equals(Collections.singletonList(0));
        assert WpLockLogic.onePlusRedDigitIndices("11:11").equals(Arrays.asList(0, 1));
        assert WpLockLogic.onePlusRedDigitIndices("01:15").equals(Collections.singletonList(1));
        assert WpLockLogic.onePlusRedDigitIndices("1:19").equals(Collections.singletonList(0));
        assert WpLockLogic.onePlusRedDigitIndices("23:11").isEmpty();
        assert WpLockLogic.onePlusRedDigitIndices("09:05").isEmpty();

        Calendar c = Calendar.getInstance();
        c.set(2026, Calendar.DECEMBER, 14, 13, 5, 0);
        assert "13:05".equals(WpLockLogic.formatClockText(c.getTime(), true));
        assert "1:05".equals(WpLockLogic.formatClockText(c.getTime(), false));
    }

    private static void testDateFormatting() {
        Calendar c = Calendar.getInstance();
        c.set(2026, Calendar.DECEMBER, 14, 13, 5, 0);
        String zh = WpLockLogic.formatWm10Date(c.getTime(), Locale.SIMPLIFIED_CHINESE);
        assert zh.contains("12月14日") : "Unexpected zh date: " + zh;
        String en = WpLockLogic.formatWm10Date(c.getTime(), Locale.US);
        assert "Monday, December 14".equals(en) : "Unexpected en date: " + en;
    }

    private static void testQuickBadgesAggregation() {
        List<WpLockLogic.RawNotif> notifs = Arrays.asList(
                new WpLockLogic.RawNotif("android", "Sys", "ignored", 999, 1, false, false, null),
                new WpLockLogic.RawNotif("com.tencent.mm", "Alice", "hi", 100, 1, false, false, "icon1"),
                new WpLockLogic.RawNotif("com.tencent.mm", "Bob", "yo", 300, 2, false, false, "icon2"),
                new WpLockLogic.RawNotif("com.tencent.mm", "Summary", "", 305, 3, false, true, "sum"),
                new WpLockLogic.RawNotif("com.music", "Playing", "Song", 500, 1, true, false, "m"),
                new WpLockLogic.RawNotif("com.mail", "Work", "PR", 250, 1, false, false, "mail"),
                new WpLockLogic.RawNotif("com.sms", "Bank", "Code", 400, 1, false, false, "sms"),
                new WpLockLogic.RawNotif("com.a", "A", "a", 50, 1, false, false, "a"),
                new WpLockLogic.RawNotif("com.b", "B", "b", 60, 1, false, false, "b"),
                new WpLockLogic.RawNotif("com.c", "C", "c", 70, 1, false, false, "c")
        );
        List<WpLockLogic.QuickBadge> badges = WpLockLogic.buildQuickBadges(notifs);
        assert badges.size() == 5 : "Expected cap at 5, got " + badges.size();
        assert "com.sms".equals(badges.get(0).pkg) && badges.get(0).count == 1;
        assert "com.tencent.mm".equals(badges.get(1).pkg) && badges.get(1).count == 3;
        assert "icon2".equals(badges.get(1).iconPayload);
        assert "com.mail".equals(badges.get(2).pkg);
    }

    private static void testDetailedStatusPriority() {
        WpLockLogic.DetailedStatus s1 = WpLockLogic.buildDetailedStatus(
                Collections.singletonList(new WpLockLogic.RawNotif("com.tencent.mm", "张三", "下午开会", 10, 1, false, false, null)),
                true, 80, "周二 07:30", true);
        assert "张三".equals(s1.line1) && "下午开会".equals(s1.line2);

        WpLockLogic.DetailedStatus s2 = WpLockLogic.buildDetailedStatus(
                Collections.emptyList(), true, 84, "周二 07:30", true);
        assert s2.line1.contains("84%");

        WpLockLogic.DetailedStatus s3 = WpLockLogic.buildDetailedStatus(
                Collections.emptyList(), false, 84, "周二 07:30", true);
        assert "下个闹钟".equals(s3.line1) && "周二 07:30".equals(s3.line2);
    }

    private static void testGestureAndUdfps() {
        // 1440x3168 @ density 4.0 (OnePlus 12)
        assert !WpLockLogic.shouldDismissOnRelease(-100f, -100f, 3168, 4f);
        assert WpLockLogic.shouldDismissOnRelease(-500f, -100f, 3168, 4f);
        assert WpLockLogic.shouldDismissOnRelease(-150f, -3500f, 3168, 4f);
        assert !WpLockLogic.shouldDismissOnRelease(-50f, -3500f, 3168, 4f);

        // OnePlus 12 UDFPS center at (720, 3168 - 816 = 2352), radius 144
        assert WpLockLogic.isInsideUdfpsZone(720f, 2352f, 1440, 3168, 816f, 144f);
        // Bottom-left clock area (200, 2900) must NOT be inside UDFPS zone
        assert !WpLockLogic.isInsideUdfpsZone(200f, 2900f, 1440, 3168, 816f, 144f);
    }

    private static void testMonochromeIconExtraction() {
        int s = 24;
        // 1. Colored card icon (WeChat-style green square with white inner glyph)
        int[] wechat = new int[s * s];
        for (int y = 0; y < s; y++) {
            for (int x = 0; x < s; x++) {
                boolean inner = x >= 7 && x <= 16 && y >= 8 && y <= 15;
                wechat[y * s + x] = inner ? 0xFFFFFFFF : 0xFF07C160;
            }
        }
        assert WpLockLogic.extractMonochromePixels(wechat, s, s);
        assert ((wechat[4 * s + 4] >>> 24) & 0xFF) == 0 : "Green bg should become transparent";
        assert ((wechat[11 * s + 11] >>> 24) & 0xFF) == 255 : "Inner white glyph should stay opaque";

        // 2. White card icon with dark glyph (QQ-style white rounded square with black penguin)
        int[] qq = new int[s * s];
        for (int y = 0; y < s; y++) {
            for (int x = 0; x < s; x++) {
                boolean corner = (x < 3 || x >= s - 3) && (y < 3 || y >= s - 3);
                boolean penguin = x >= 8 && x <= 15 && y >= 6 && y <= 18;
                qq[y * s + x] = corner ? 0x00000000 : (penguin ? 0xFF111111 : 0xFFFFFFFF);
            }
        }
        assert WpLockLogic.extractMonochromePixels(qq, s, s);
        assert ((qq[5 * s + 5] >>> 24) & 0xFF) == 0 : "White card bg should become transparent";
        assert ((qq[12 * s + 12] >>> 24) & 0xFF) == 255 : "Dark penguin should become crisp white";

        // 3. Standard Android transparent monochrome glyph
        int[] aosp = new int[s * s];
        for (int y = 0; y < s; y++) {
            for (int x = 0; x < s; x++) {
                boolean stroke = (x == 12 && y >= 4 && y <= 19) || (y == 12 && x >= 4 && x <= 19);
                aosp[y * s + x] = stroke ? 0xFF333333 : 0x00000000;
            }
        }
        assert WpLockLogic.extractMonochromePixels(aosp, s, s);
        assert ((aosp[0] >>> 24) & 0xFF) == 0;
        assert aosp[12 * s + 12] == 0xFFFFFFFF;
    }

    private static void testAppfilterParsingAndResolution() {
        String[] full = WpLockLogic.parseAppfilterComponent(
                "ComponentInfo{com.tencent.mm/com.tencent.mm.ui.LauncherUI}");
        assert full != null && "com.tencent.mm".equals(full[0])
                && "com.tencent.mm.ui.LauncherUI".equals(full[1]);

        String[] shortCls = WpLockLogic.parseAppfilterComponent("ComponentInfo{com.tencent.mm/.ui.LauncherUI}");
        assert shortCls != null && "com.tencent.mm.ui.LauncherUI".equals(shortCls[1]);

        String[] alias = WpLockLogic.parseAppfilterComponent(":CAMERA");
        assert alias != null && ":CAMERA".equals(alias[0]) && "".equals(alias[1]);

        assert WpLockLogic.parseAppfilterComponent("broken") == null;
        assert WpLockLogic.parseAppfilterComponent("") == null;

        // Installed-package filter drops uninstalled apps while retaining installed apps & aliases.
        Set<String> installed = new HashSet<>(Arrays.asList("com.tencent.mm", "com.android.dialer"));
        Map<String, String> map = new HashMap<>();
        WpLockLogic.putAppfilterEntry(map, installed,
                "ComponentInfo{com.uninstalled.app/com.uninstalled.app.Main}", "nope");
        WpLockLogic.putAppfilterEntry(map, installed,
                "ComponentInfo{com.android.dialer/com.android.dialer.CallLogActivity}", "calllog");
        WpLockLogic.putAppfilterEntry(map, installed,
                "ComponentInfo{com.android.dialer/com.android.dialer.MainDialer}", "phone");
        WpLockLogic.putAppfilterEntry(map, installed,
                "ComponentInfo{com.tencent.mm/.ui.LauncherUI}", "wechat");
        WpLockLogic.putAppfilterEntry(map, installed, ":CAMERA", "google_camera");

        assert !map.containsKey("com.uninstalled.app") : "Uninstalled package should be skipped";
        assert "phone".equals(WpLockLogic.resolveIconDrawableName(
                map, "com.android.dialer", "com.android.dialer.MainDialer", null))
                : "Exact launch activity must beat earlier package-level entry";
        assert "calllog".equals(WpLockLogic.resolveIconDrawableName(
                map, "com.android.dialer", "com.android.dialer.UnknownActivity", null))
                : "Package fallback should work when exact activity misses";
        assert "wechat".equals(WpLockLogic.resolveIconDrawableName(
                map, "com.tencent.mm", ".ui.LauncherUI", null));
        assert "google_camera".equals(WpLockLogic.resolveIconDrawableName(
                map, "com.oplus.camera", "com.oplus.camera.Camera", ":CAMERA"));

        // QuickBadge preserves fromIconPack flag when merging notifications.
        List<WpLockLogic.QuickBadge> badges = WpLockLogic.buildQuickBadges(Arrays.asList(
                new WpLockLogic.RawNotif("com.tencent.mm", "A", "1", 10, 1, false, false, "old", false),
                new WpLockLogic.RawNotif("com.tencent.mm", "B", "2", 20, 1, false, false, "pack", true)
        ));
        assert badges.size() == 1 && badges.get(0).fromIconPack && "pack".equals(badges.get(0).iconPayload);
    }

    private static void testCornerActionNormalization() {
        assert WpLockLogic.CORNER_CAMERA.equals(WpLockLogic.normalizeCornerAction(null));
        assert WpLockLogic.CORNER_CAMERA.equals(WpLockLogic.normalizeCornerAction(""));
        assert WpLockLogic.CORNER_CAMERA.equals(WpLockLogic.normalizeCornerAction("  @camera "));
        assert WpLockLogic.CORNER_FLASHLIGHT.equals(WpLockLogic.normalizeCornerAction("@flashlight"));
        assert WpLockLogic.CORNER_NONE.equals(WpLockLogic.normalizeCornerAction("@none"));
        assert "pkg:com.tencent.mm".equals(WpLockLogic.normalizeCornerAction("pkg: com.tencent.mm "));
        assert WpLockLogic.CORNER_CAMERA.equals(WpLockLogic.normalizeCornerAction("pkg:   "));
        assert WpLockLogic.CORNER_CAMERA.equals(WpLockLogic.normalizeCornerAction("invalid"));

        assert "com.tencent.mm".equals(WpLockLogic.cornerTargetPackage("pkg:com.tencent.mm"));
        assert WpLockLogic.cornerTargetPackage("@camera") == null;
        assert WpLockLogic.cornerTargetPackage("@flashlight") == null;
        assert WpLockLogic.cornerTargetPackage("@none") == null;
    }

    private static void testCollapsedNotificationCounting() {
        // QQ collapsed group title: "NUAA Black Yuan Club(4条新消息)" with n.number = 0
        assert WpLockLogic.extractNotificationCount(
                0, "NUAA Black Yuan Club(4条新消息)", "Griffin: ada才有fp8", null, "", 0) == 4;
        // WeChat leading bracket counter in body
        assert WpLockLogic.extractNotificationCount(
                0, "开发群", "[32条] 张三: 晚上聚餐", null, "", 0) == 32;
        // Chinese summary sentence
        assert WpLockLogic.extractNotificationCount(
                0, "微信", "2个联系人发来5条消息", null, "", 0) == 5;
        // Plus suffix ("99+")
        assert WpLockLogic.extractNotificationCount(
                0, "大群(99+条新消息)", "hi", null, "", 0) == 100;
        // English messaging summary
        assert WpLockLogic.extractNotificationCount(
                0, "Telegram", "3 new messages", null, "", 0) == 3;
        // Structured MessagingStyle / InboxStyle count beats n.number = 1
        assert WpLockLogic.extractNotificationCount(
                1, "Alice", "latest msg", null, "", 6) == 6;
        // Plain single message stays 1 (and numbers inside chat text don't false-trigger)
        assert WpLockLogic.extractNotificationCount(
                0, "Alice", "明天8点见", null, "", 0) == 1;
        // Blank notifications do not create phantom badges
        assert WpLockLogic.buildQuickBadges(Collections.singletonList(
                new WpLockLogic.RawNotif("com.silent", "", "   ", 10, 1, false, false, null)
        )).isEmpty();
    }
}
