package com.oso.xmbhome;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.Settings;

/**
 * The TV's own screensaver and sleep timers, which XMB Settings can set: whether XMB's screensaver
 * (XmbDream) is the one the TV starts, after how long, and how long after that the TV sleeps.
 * Writing them needs two permissions only ADB can grant:
 * adb shell pm grant com.oso.xmbhome android.permission.WRITE_SECURE_SETTINGS
 * adb shell appops set com.oso.xmbhome WRITE_SETTINGS allow
 */
final class Screensaver {
    private static final String COMPONENTS = "screensaver_components", ENABLED = "screensaver_enabled",
            SLEEP = "sleep_timeout", DEFAULT = "screensaver_default_component";

    private Screensaver() {}

    static ComponentName ours(Context c) {
        return new ComponentName(c, XmbDream.class);
    }

    static boolean canChange(Context c) {
        return c.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
                && Settings.System.canWrite(c);
    }

    static boolean isOurs(Context c) {
        String s = Settings.Secure.getString(c.getContentResolver(), COMPONENTS);
        return s != null && s.contains(ours(c).flattenToString());
    }

    /** XMB's screensaver, or the TV's usual one back. */
    static void setOurs(Context c, boolean on) {
        String usual = Settings.Secure.getString(c.getContentResolver(), DEFAULT);
        Settings.Secure.putString(c.getContentResolver(), COMPONENTS,
                on ? ours(c).flattenToString() : usual != null ? usual : "");
        Settings.Secure.putInt(c.getContentResolver(), ENABLED, 1);
    }

    /** Time without a key before the screensaver starts. */
    static long startAfterMs(Context c) {
        return Settings.System.getLong(c.getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT, 300_000);
    }

    /** How long the screensaver runs before the TV sleeps. */
    static long sleepDelayMs(Context c) {
        long sleep = Settings.Secure.getLong(c.getContentResolver(), SLEEP, -1);
        return sleep <= 0 ? -1 : Math.max(0, sleep - startAfterMs(c));
    }

    /** The TV counts sleep from the last key, so its timer is the screensaver's start plus the delay. */
    static void setTimes(Context c, long startMs, long delayMs) {
        Settings.System.putLong(c.getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT, startMs);
        Settings.Secure.putLong(c.getContentResolver(), SLEEP, startMs + delayMs);
    }

    static String duration(long ms) {
        if (ms < 0) return "Never";
        long min = ms / 60_000;
        if (min < 60) return min == 1 ? "1 minute" : min + " minutes";
        long h = min / 60;
        return h == 1 ? "1 hour" : h + " hours";
    }
}
