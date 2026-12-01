package com.oso.xmbhome;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.Uri;
import android.provider.Settings;
import android.text.TextUtils;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Builds the cross bar: Settings, Inputs, Music, Now Playing (while XMB plays music), Video, Watch, TV, Apps. */
final class Catalog {
    static final String TV_APP = "com.mediatek.wwtv.tvcenter";
    static final String TV_SETTINGS = "com.android.tv.settings";
    static final int VIDEO = 3;
    static final String SETTINGS = "Settings", INPUTS = "Inputs", MUSIC = "Music", VIDEO_NAME = "Video",
            WATCH = "Watch", TV = "TV", APPS = "Apps", NOW_PLAYING = "Now Playing";
    /** Every column, in cross-bar order; Settings can't be hidden, or there'd be no way back. */
    static final String[] COLUMNS = {SETTINGS, INPUTS, MUSIC, NOW_PLAYING, VIDEO_NAME, WATCH, TV, APPS};
    /** Screen-mirroring receivers: shown under Inputs, as a way in, rather than as apps. */
    static final String[][] MIRRORING = {
            {"io.github.jqssun.airplay", "AirPlay", "Mirror an iPhone, iPad or Mac"},
            {"com.ionitech.airscreen", "AirScreen", "AirPlay, Google Cast and Miracast"}};

    enum Kind { APP, SETTING, XMB_SETTINGS, INPUT, SHOW, CHANNEL, GUIDE, MUSIC, NOW_PLAYING, PLAYER, CONTROL, QUEUE }

    static final class Category {
        final String name;
        final int icon;
        String label;        // a folder open in this column: its name, shown under the icon
        final List<Item> items = new ArrayList<>();
        int selected;

        Category(String name, int icon) { this.name = name; this.icon = icon; }
    }

    static final class Item {
        Kind kind = Kind.SETTING;
        String key;          // stable across rebuilds: keeps the selection and the user's order
        String title;
        int icon;            // XMB vector, or 0 for a picture
        Drawable banner;     // app banner or icon, or a picture from a feed
        boolean isBanner;    // 16:9 banner rather than a square icon
        String pkg;          // the app it opens, for Now Playing
        String sub;          // shown under the focused title: episode, time left
        String id, seriesId; // Jellyfin item, QuasiTV channel or album; the show of an episode
        Library.Entry entry; // music: a folder, song or action from the library
        String image;        // music: a cover still to download
        Intent intent;
        String fallbackPkg;  // Live TV: open the TV app if the tuner URI isn't handled
        boolean overlay;     // opens as a panel over Home: no fade-out, Home stays visible behind it
    }

    static List<Category> build(Context c, Feeds.Snapshot feeds, NowPlaying.Info np, Prefs prefs) {
        List<Category> cats = new ArrayList<>();
        cats.add(settings(c));
        Category inputs = inputs(c);
        cats.add(inputs);
        Category music = new Category(MUSIC, R.drawable.xmb_music);
        Category video = new Category(VIDEO_NAME, R.drawable.xmb_video);
        Category apps = new Category(APPS, R.drawable.xmb_apps);
        music(c, music, np);
        Set<String> taken = new HashSet<>();
        for (Item it : inputs.items) if (it.pkg != null) taken.add(it.pkg);
        sortApps(c, prefs, taken, music, video, apps);
        Intent all = tvSettings(c, new Intent(Settings.ACTION_APPLICATION_SETTINGS), ".AllAppsActivity");
        if (resolves(c, all)) {
            Item it = setting("All Apps", R.drawable.xmb_folder, all);
            it.key = "all_apps";
            apps.items.add(it);
        }
        cats.add(music);
        cats.add(nowPlaying(c));
        cats.add(video);
        cats.add(watch(c, feeds));
        cats.add(tv(c, feeds, prefs));
        cats.add(apps);
        return cats;
    }

    private static Category settings(Context c) {
        Category s = new Category(SETTINGS, R.drawable.xmb_settings);
        Item xmb = setting("XMB Settings", R.drawable.xmb_settings, null);
        xmb.kind = Kind.XMB_SETTINGS;
        xmb.key = "xmb_settings";
        xmb.sub = "Theme, columns, clock, Jellyfin";
        s.items.add(xmb);
        addIfResolves(c, s, "Display Settings", R.drawable.xmb_display, Settings.ACTION_DISPLAY_SETTINGS, null, true);
        addIfResolves(c, s, "Sound Settings", R.drawable.xmb_sound, Settings.ACTION_SOUND_SETTINGS, ".SoundActivity", true);
        addIfResolves(c, s, "Network Settings", R.drawable.xmb_network, Settings.ACTION_WIFI_SETTINGS, null, false);
        addIfResolves(c, s, "All Settings", R.drawable.xmb_system, Settings.ACTION_SETTINGS, ".MainSettings", false);
        return s;
    }

    private static void addIfResolves(Context c, Category cat, String title, int icon, String action, String preferredClass, boolean overlay) {
        Intent i = tvSettings(c, new Intent(action), preferredClass);
        if (!resolves(c, i)) return;
        Item it = setting(title, icon, i);
        it.key = "setting:" + action;
        it.overlay = overlay;
        cat.items.add(it);
    }

    /**
     * Point the action at one TV Settings screen: on this TV some actions have two handlers in
     * TV Settings itself (Sound, Apps) and would otherwise open a chooser.
     */
    private static Intent tvSettings(Context c, Intent i, String preferredClass) {
        List<ResolveInfo> found = c.getPackageManager().queryIntentActivities(new Intent(i).setPackage(TV_SETTINGS), 0);
        if (found.isEmpty()) return i;
        ActivityInfo pick = found.get(0).activityInfo;
        for (ResolveInfo ri : found) {
            if (preferredClass != null && ri.activityInfo.name.endsWith(preferredClass)) pick = ri.activityInfo;
        }
        return new Intent(i).setComponent(new ComponentName(pick.packageName, pick.name));
    }

    private static Item setting(String title, int icon, Intent i) {
        Item it = new Item();
        it.title = title;
        it.icon = icon;
        it.intent = i;
        return it;
    }

    private static boolean resolves(Context c, Intent i) {
        return i.resolveActivity(c.getPackageManager()) != null;
    }

    /** Live TV first, then HDMI ports by number, with the names given in TV settings, then mirroring. */
    private static Category inputs(Context c) {
        Category cat = new Category(INPUTS, R.drawable.xmb_inputs);
        TvInputManager tim = c.getSystemService(TvInputManager.class);
        String tunerId = null;
        List<String[]> hdmi = new ArrayList<>();   // {sortKey, title, inputId}
        if (tim != null) {
            for (TvInputInfo info : tim.getTvInputList()) {
                if (info.isHidden(c)) continue;
                if (info.getType() == TvInputInfo.TYPE_TUNER) {
                    if (tunerId == null) tunerId = info.getId();
                    continue;
                }
                if (info.getType() != TvInputInfo.TYPE_HDMI || info.getParentId() != null) continue;
                String def = String.valueOf(info.loadLabel(c));
                CharSequence custom = info.loadCustomLabel(c);
                String title = !TextUtils.isEmpty(custom) ? custom.toString() : def;
                hdmi.add(new String[] {def, title, info.getId()});
            }
        }
        Item live = new Item();
        live.kind = Kind.INPUT;
        live.key = "live_tv";
        live.title = "Live TV";
        live.icon = R.drawable.xmb_livetv;
        // The MediaTek TV app ignores channels-for-input URIs but switches to the tuner when
        // handed the tuner's id as a passthrough URI (verified on the 55PUD7908).
        live.intent = tunerId != null
                ? new Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(tunerId))
                : c.getPackageManager().getLeanbackLaunchIntentForPackage(TV_APP);
        live.fallbackPkg = TV_APP;
        if (live.intent != null) cat.items.add(live);
        hdmi.sort((a, b) -> a[0].compareTo(b[0]));
        for (String[] h : hdmi) {
            Item it = new Item();
            it.kind = Kind.INPUT;
            it.key = "input:" + h[2];
            it.title = h[1];
            it.icon = R.drawable.xmb_inputs;
            it.intent = new Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(h[2]));
            cat.items.add(it);
        }
        for (String[] m : MIRRORING) {
            Intent open = c.getPackageManager().getLeanbackLaunchIntentForPackage(m[0]);
            if (open == null) continue;
            Item it = setting(m[1], R.drawable.xmb_network, open);
            it.kind = Kind.INPUT;
            it.key = m[0];
            it.pkg = m[0];
            it.sub = m[2];
            cat.items.add(it);
        }
        return cat;
    }

    /** What's playing (with controls), then the music library's folders; the music apps follow. */
    private static void music(Context c, Category cat, NowPlaying.Info np) {
        // XMB's own music has its own column; the card is for what other apps play.
        if (np != null && np.controller != null && !c.getPackageName().equals(np.pkg)) {
            Item it = new Item();
            it.kind = Kind.NOW_PLAYING;
            it.key = "now_playing";
            it.pkg = np.pkg;
            it.title = !TextUtils.isEmpty(np.title) ? np.title : "Now Playing";
            String state = np.playing ? "Playing" : "Paused";
            it.sub = TextUtils.isEmpty(np.artist) ? state : state + " · " + np.artist;
            if (np.art != null) {
                it.banner = new BitmapDrawable(c.getResources(), Feeds.crop(np.art, 136, 136));
            } else {
                it.icon = R.drawable.xmb_play;
            }
            cat.items.add(it);
        }
        Library lib = Library.current(c);
        if (lib == null) return;
        for (Library.Entry e : Library.roots()) cat.items.add(musicItem(e));
    }

    /**
     * While XMB plays music: the song (OK opens the player), the controls, then Up Next, where OK
     * skips ahead to that song. Gone when the music stops.
     */
    private static Category nowPlaying(Context c) {
        Category cat = new Category(NOW_PLAYING, R.drawable.xmb_play);
        MusicService.State s = MusicService.state();
        if (!MusicService.active() || s.track == null) return cat;
        Item song = new Item();
        song.kind = Kind.PLAYER;
        song.key = "np:song";
        song.title = s.track.title;
        String who = s.track.artist == null ? "" : s.track.artist;
        song.sub = (s.buffering ? "Loading" : s.playing ? "Playing" : "Paused") + (who.isEmpty() ? "" : " · " + who)
                + " · " + (s.index + 1) + " of " + s.size;
        if (s.art != null) song.banner = new BitmapDrawable(c.getResources(), Feeds.crop(s.art, 136, 136));
        else song.icon = R.drawable.xmb_music;
        cat.items.add(song);
        cat.items.add(control(s.playing || s.buffering ? "Pause" : "Play", MusicService.CMD_TOGGLE, R.drawable.xmb_play, null));
        cat.items.add(control("Next", MusicService.CMD_NEXT, R.drawable.xmb_play, null));
        cat.items.add(control("Previous", MusicService.CMD_PREVIOUS, R.drawable.xmb_play, null));
        cat.items.add(control("Shuffle", MusicService.CMD_SHUFFLE, R.drawable.xmb_music, s.shuffle ? "On" : "Off"));
        cat.items.add(control("Repeat", MusicService.CMD_REPEAT, R.drawable.xmb_music,
                new String[] {"Off", "All", "One"}[s.repeat]));
        cat.items.add(control("Stop", MusicService.CMD_STOP, R.drawable.xmb_folder, null));
        int n = s.index + 1;
        for (Library.Track t : MusicService.upNext(50)) {
            Item it = new Item();
            it.kind = Kind.QUEUE;
            it.key = "np:q:" + n + ":" + t.id;
            it.id = String.valueOf(n++);
            it.title = t.title;
            it.sub = "Up Next · " + t.artist;
            it.icon = R.drawable.xmb_play;
            cat.items.add(it);
        }
        return cat;
    }

    private static Item control(String title, String cmd, int icon, String state) {
        Item it = new Item();
        it.kind = Kind.CONTROL;
        it.key = "np:" + cmd;
        it.id = cmd;
        it.title = title;
        it.sub = state;
        it.icon = icon;
        return it;
    }

    /** A row for something from the music library; its cover, if any, is fetched once it's shown. */
    static Item musicItem(Library.Entry e) {
        Item it = new Item();
        it.kind = Kind.MUSIC;
        it.entry = e;
        it.key = "music:" + e.kind + ":" + e.id;
        it.title = e.title;
        it.sub = e.sub;
        it.image = e.image;
        switch (e.kind) {
            case SEARCH: it.icon = R.drawable.xmb_network; break;
            case SHUFFLE_LIBRARY: case SHUFFLE: it.icon = R.drawable.xmb_music; break;
            case PLAY_ALL: case SONG: it.icon = R.drawable.xmb_play; break;
            default: it.icon = R.drawable.xmb_folder; break;
        }
        return it;
    }

    /** Jellyfin's Continue Watching, Next Up and Recently Added; each opens the item's page. */
    private static Category watch(Context c, Feeds.Snapshot feeds) {
        Category cat = new Category(WATCH, R.drawable.xmb_play);
        if (feeds == null || !installed(c, Feeds.JELLYFIN)) return cat;
        for (Feeds.Show sh : feeds.shows) {
            Item it = new Item();
            it.kind = Kind.SHOW;
            it.key = "show:" + (sh.seriesId != null ? sh.seriesId : sh.id);
            it.id = sh.id;
            it.seriesId = sh.seriesId;
            it.title = sh.title;
            it.sub = sh.sub;
            it.pkg = Feeds.JELLYFIN;
            it.icon = R.drawable.xmb_video;
            thumb(c, it, feeds, sh.image);
            it.intent = jellyfinItem(sh.id);
            cat.items.add(it);
        }
        return cat;
    }

    /** Clears the task: Jellyfin only reads the item id when its start screen is created. */
    static Intent jellyfinItem(String id) {
        return new Intent()
                .setComponent(new ComponentName(Feeds.JELLYFIN, Feeds.JELLYFIN_START))
                .putExtra("ItemId", id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
    }

    /** QuasiTV's guide, then favourite channels, then the rest; a channel opens QuasiTV tuned to it. */
    private static Category tv(Context c, Feeds.Snapshot feeds, Prefs prefs) {
        Category cat = new Category(TV, R.drawable.xmb_livetv);
        Intent guide = c.getPackageManager().getLeanbackLaunchIntentForPackage(Feeds.QUASI_PKG);
        if (guide == null) return cat;
        Item g = setting("Guide", R.drawable.xmb_folder, guide);
        g.kind = Kind.GUIDE;
        g.key = "guide";
        g.pkg = Feeds.QUASI_PKG;
        g.sub = "QuasiTV";
        cat.items.add(g);
        if (feeds == null) return cat;
        Set<String> favs = prefs.favouriteChannels(), hidden = prefs.hiddenChannels();
        List<Item> favItems = new ArrayList<>(), rest = new ArrayList<>();
        for (Feeds.Channel ch : feeds.channels) {
            String id = String.valueOf(ch.id);
            if (hidden.contains(id)) continue;
            Item it = setting(ch.name, R.drawable.xmb_livetv,
                    new Intent(Intent.ACTION_VIEW, Uri.parse("quasitv://channel/" + ch.id)).setPackage(Feeds.QUASI_PKG));
            it.kind = Kind.CHANNEL;
            it.key = "channel:" + id;
            it.id = id;
            it.pkg = Feeds.QUASI_PKG;
            it.sub = favs.contains(id) ? "★ " + (ch.sub == null ? "Favourite" : ch.sub) : ch.sub;
            thumb(c, it, feeds, ch.image);
            (favs.contains(id) ? favItems : rest).add(it);
        }
        cat.items.addAll(favItems);
        cat.items.addAll(rest);
        return cat;
    }

    /** A 16:9 picture from the feed replaces the item's XMB icon once it has been downloaded. */
    private static void thumb(Context c, Item it, Feeds.Snapshot feeds, String image) {
        Bitmap b = image == null ? null : feeds.thumbs.get(image);
        if (b == null) return;
        it.banner = new BitmapDrawable(c.getResources(), b);
        it.isBanner = true;
        it.icon = 0;
    }

    static boolean installed(Context c, String pkg) {
        try {
            c.getPackageManager().getApplicationInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /**
     * Music and Video are shortcuts to the apps for those; Apps has every app, A to Z (after the
     * ones pinned in config.xml), phone-style apps without a TV banner included.
     */
    private static void sortApps(Context c, Prefs prefs, Set<String> taken, Category music, Category video, Category apps) {
        PackageManager pm = c.getPackageManager();
        Set<String> hidden = set(c, R.array.hidden_packages), musicPkgs = set(c, R.array.music_packages),
                appPkgs = set(c, R.array.apps_packages);
        hidden.addAll(prefs.hiddenApps());
        hidden.addAll(taken);
        List<String> first = Arrays.asList(c.getResources().getStringArray(R.array.video_first));
        // TV apps first, so an app with both kinds of launcher opens its TV one.
        List<ResolveInfo> found = new ArrayList<>();
        found.addAll(pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0));
        int tvCount = found.size();
        found.addAll(pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0));
        Set<String> seen = new HashSet<>();
        List<Item> rest = new ArrayList<>(), musicApps = new ArrayList<>(), pinned = new ArrayList<>(), all = new ArrayList<>();
        Item[] firsts = new Item[first.size()];
        for (int i = 0; i < found.size(); i++) {
            ResolveInfo ri = found.get(i);
            String pkg = ri.activityInfo.packageName;
            if (pkg.equals(c.getPackageName()) || hidden.contains(pkg) || !seen.add(pkg)) continue;
            boolean tv = i < tvCount;
            if (appPkgs.contains(pkg)) { pinned.add(appItem(c, ri, tv)); continue; }
            all.add(appItem(c, ri, tv));
            if (!tv) continue;   // phone-style apps only in Apps
            Item it = appItem(c, ri, true);
            if (musicPkgs.contains(pkg)) musicApps.add(it);
            else if (first.contains(pkg)) firsts[first.indexOf(pkg)] = it;
            else rest.add(it);
        }
        Collator collator = Collator.getInstance();
        rest.sort((a, b) -> collator.compare(a.title, b.title));
        all.sort((a, b) -> collator.compare(a.title, b.title));
        List<Item> videoApps = new ArrayList<>();
        for (Item it : firsts) if (it != null) videoApps.add(it);
        videoApps.addAll(rest);
        pinned.addAll(all);
        music.items.addAll(ordered(musicApps, prefs.order(MUSIC)));
        video.items.addAll(ordered(videoApps, prefs.order(VIDEO_NAME)));
        apps.items.addAll(ordered(pinned, prefs.order(APPS)));
    }

    /** One row for an app: its TV banner if it has one, else its icon. */
    private static Item appItem(Context c, ResolveInfo ri, boolean tv) {
        PackageManager pm = c.getPackageManager();
        ActivityInfo ai = ri.activityInfo;
        Item it = new Item();
        it.kind = Kind.APP;
        it.key = ai.packageName;
        it.pkg = ai.packageName;
        it.title = ri.loadLabel(pm).toString();
        Drawable art = ai.loadBanner(pm);
        if (art == null) art = ai.applicationInfo.loadBanner(pm);
        it.isBanner = art != null;
        if (art == null) art = ri.loadIcon(pm);
        it.banner = shrink(c, art, it.isBanner);
        it.intent = new Intent(Intent.ACTION_MAIN)
                .addCategory(tv ? Intent.CATEGORY_LEANBACK_LAUNCHER : Intent.CATEGORY_LAUNCHER)
                .setComponent(new ComponentName(ai.packageName, ai.name))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        return it;
    }

    /** The user's order first (set from the Options menu); apps it doesn't know keep theirs, after. */
    private static List<Item> ordered(List<Item> items, List<String> order) {
        if (order.isEmpty()) return items;
        List<Item> out = new ArrayList<>(items);
        out.sort((a, b) -> Integer.compare(rank(order, a.key), rank(order, b.key)));
        return out;
    }

    private static int rank(List<String> order, String key) {
        int i = order.indexOf(key);
        return i < 0 ? Integer.MAX_VALUE : i;
    }

    /** Banners can be decoded at several times the size shown; keep only a bitmap of the drawn size. */
    private static Drawable shrink(Context c, Drawable d, boolean banner) {
        if (d == null) return null;
        float dp = c.getResources().getDisplayMetrics().density;
        int w = Math.round((banner ? 96 : 68) * dp), h = Math.round((banner ? 54 : 68) * dp);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Rect old = d.copyBounds();
        d.setBounds(0, 0, w, h);
        d.draw(new Canvas(b));
        d.setBounds(old);
        return new BitmapDrawable(c.getResources(), b);
    }

    private static Set<String> set(Context c, int res) {
        return new HashSet<>(Arrays.asList(c.getResources().getStringArray(res)));
    }

    private Catalog() {}
}
