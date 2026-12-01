package com.oso.xmbhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** XMB Settings, and what the Options menu changes: one SharedPreferences file, read where used. */
final class Prefs {
    static final String START_AUTO = "auto";
    /** Theme colours besides the PS3's colour of the month, as {name, 0xRRGGBB}. */
    static final Object[][] COLOURS = {
            {"Blue", 0x0000FF}, {"Navy", 0x00008B}, {"Teal", 0x208080}, {"Green", 0x228B22},
            {"Gold", 0xF0E68C}, {"Copper", 0xB5703A}, {"Red", 0xC81E28}, {"Pink", 0xFF69B4},
            {"Purple", 0x800080}, {"Lavender", 0xE0B0FF}, {"Silver", 0xC0C0C0}};
    static final int[] SCREENSAVER_MINUTES = {1, 2, 5, 10, 0};
    static final String SCREENSAVER_WAVES = "waves", SCREENSAVER_ARTWORK = "artwork";

    private final SharedPreferences p;

    Prefs(Context c) {
        p = c.getSharedPreferences("xmb", Context.MODE_PRIVATE);
    }

    // ---------------------------------------------------------------- look

    /** -1 for the PS3's colour of the month. */
    int colour() { return p.getInt("colour", -1); }
    void setColour(int rgb) { p.edit().putInt("colour", rgb).apply(); }

    /** Brightness follows the hour (black at night), or stays at its daytime best. */
    boolean followHour() { return p.getBoolean("follow_hour", true); }
    void setFollowHour(boolean b) { p.edit().putBoolean("follow_hour", b).apply(); }

    boolean clock24() { return p.getBoolean("clock24", true); }
    void setClock24(boolean b) { p.edit().putBoolean("clock24", b).apply(); }

    /** The TV screensaver's look: the waves, or the waves under artwork from Jellyfin. */
    String screensaverStyle() { return p.getString("ss_style", SCREENSAVER_ARTWORK); }
    void setScreensaverStyle(String s) { p.edit().putString("ss_style", s).apply(); }

    boolean screensaverClock() { return p.getBoolean("ss_clock", true); }
    void setScreensaverClock(boolean b) { p.edit().putBoolean("ss_clock", b).apply(); }

    /** XMB's own dimming while it's on screen, in minutes; 0 = never. */
    int screensaverMinutes() { return p.getInt("screensaver", 2); }
    void setScreensaverMinutes(int m) { p.edit().putInt("screensaver", m).apply(); }

    // ---------------------------------------------------------------- cross bar

    /** A category name, or START_AUTO: Watch when there is something in it, else Video. */
    String startColumn() { return p.getString("start", START_AUTO); }
    void setStartColumn(String name) { p.edit().putString("start", name).apply(); }

    Set<String> hiddenColumns() { return set("hidden_columns"); }

    /** The cross bar's columns, left to right; any column not in it (a new one) goes where it was. */
    List<String> columnOrder() {
        List<String> saved = order("__columns");
        List<String> out = new ArrayList<>(Arrays.asList(Catalog.COLUMNS));
        if (saved.isEmpty()) return out;
        out.removeAll(saved);
        List<String> merged = new ArrayList<>();
        for (String col : saved) if (Arrays.asList(Catalog.COLUMNS).contains(col)) merged.add(col);
        for (String col : out) merged.add(Math.min(Arrays.asList(Catalog.COLUMNS).indexOf(col), merged.size()), col);
        return merged;
    }

    void setColumnOrder(List<String> columns) { setOrder("__columns", columns); }
    void setColumnHidden(String name, boolean hidden) { toggle("hidden_columns", name, hidden); }

    Set<String> hiddenApps() { return set("hidden_apps"); }
    void setAppHidden(String pkg, boolean hidden) { toggle("hidden_apps", pkg, hidden); }

    /** The user's order for a column, by item key; items not in it follow in their own order. */
    List<String> order(String column) {
        String s = p.getString("order_" + column, "");
        return s.isEmpty() ? new ArrayList<>() : new ArrayList<>(Arrays.asList(s.split("\n")));
    }

    void setOrder(String column, List<String> keys) {
        p.edit().putString("order_" + column, TextUtils.join("\n", keys)).apply();
    }

    // ---------------------------------------------------------------- feeds

    /** "jellyfin" or "navidrome": where the Music column's library comes from; null for whichever is set up. */
    String musicLibrary() { return p.getString("music_library", null); }
    void setMusicLibrary(String name) { p.edit().putString("music_library", name).apply(); }

    /** Music folders are kept on the TV and shown at once, then brought up to date. */
    boolean cacheFolders() { return p.getBoolean("cache_folders", true); }
    void setCacheFolders(boolean b) { p.edit().putBoolean("cache_folders", b).apply(); }

    /** How many of the next songs to download while one plays: 0, 1 or 3. */
    int songsAhead() { return p.getInt("songs_ahead", 1); }
    void setSongsAhead(int n) { p.edit().putInt("songs_ahead", n).apply(); }

    /** How much room downloaded songs may take, in MB. */
    int songsLimitMb() { return p.getInt("songs_limit", 500); }
    void setSongsLimitMb(int mb) { p.edit().putInt("songs_limit", mb).apply(); }

    Set<String> favouriteChannels() { return set("fav_channels"); }
    void setChannelFavourite(long id, boolean fav) { toggle("fav_channels", String.valueOf(id), fav); }

    Set<String> hiddenChannels() { return set("hidden_channels"); }
    void setChannelHidden(long id, boolean hidden) { toggle("hidden_channels", String.valueOf(id), hidden); }

    // ---------------------------------------------------------------- helpers

    private Set<String> set(String key) {
        return new HashSet<>(p.getStringSet(key, new HashSet<>()));
    }

    private void toggle(String key, String value, boolean in) {
        Set<String> s = set(key);
        if (in) s.add(value); else s.remove(value);
        p.edit().putStringSet(key, s).apply();
    }
}
