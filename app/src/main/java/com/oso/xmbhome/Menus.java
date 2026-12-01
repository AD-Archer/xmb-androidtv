package com.oso.xmbhome;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** The pages of the side panel: XMB Settings, and the Options menu for whatever is focused. */
final class Menus {
    /** What the pages need from Home. */
    interface Host {
        Prefs prefs();
        Feeds feeds();
        Feeds.Snapshot snapshot();
        /** Something changed: re-read the look (colour, clock, screensaver) and, if asked, rebuild the columns. */
        void changed(boolean columns);
        void open(Catalog.Item it);
        /** Moves an app up (-1) or down (+1) its column. */
        void move(Catalog.Item it, int delta);
        void toast(String text);
        /** Opens the music playback screen. */
        void showPlayer();
        /** Opens a music folder (an album, say) in the Music column. */
        void openFolder(Library.Entry folder);
        /** Asks for a server, user name and password with the TV keyboard: "jellyfin" or "navidrome". */
        void signIn(String service);
        /** Shows the screensaver now, until a key is pressed. */
        void previewScreensaver();
    }

    private final Context c;
    private final Host host;

    Menus(Context c, Host host) {
        this.c = c;
        this.host = host;
    }

    // ---------------------------------------------------------------- XMB Settings

    Panel.Page settings() {
        return new Panel.Page("XMB Settings", () -> {
            Prefs p = host.prefs();
            List<Panel.Entry> e = new ArrayList<>();
            e.add(new Panel.Entry("Theme Colour").detail(colourName(p.colour())).open(colourPage()));
            e.add(new Panel.Entry("Brightness").detail(p.followHour() ? "By time of day" : "Always bright").open(choice(
                    "Brightness", new String[] {"By time of day", "Always bright"},
                    () -> p.followHour() ? 0 : 1, i -> p.setFollowHour(i == 0))));
            e.add(new Panel.Entry("Clock").detail(p.clock24() ? "24-hour" : "12-hour").open(choice(
                    "Clock", new String[] {"24-hour", "12-hour"}, () -> p.clock24() ? 0 : 1, i -> p.setClock24(i == 0))));
            e.add(new Panel.Entry("Screensaver").detail(Screensaver.isOurs(c) ? "XMB" : "TV's own").open(tvScreensaverPage()));
            e.add(new Panel.Entry("Start On").detail(startName(p.startColumn())).open(startPage()));
            e.add(new Panel.Entry("Columns").open(columnsPage()));
            e.add(new Panel.Entry("Column Order").open(columnOrderPage()));
            e.add(new Panel.Entry("Hidden Apps").detail(count(p.hiddenApps().size())).open(hiddenAppsPage()));
            e.add(new Panel.Entry("Hidden Channels").detail(count(p.hiddenChannels().size())).open(hiddenChannelsPage()));
            e.add(new Panel.Entry("Sign In").open(signInPage()));
            e.add(new Panel.Entry("Jellyfin User").detail(userName()).open(usersPage()));
            e.add(new Panel.Entry("Music Library").detail(libraryName()).open(libraryPage()));
            e.add(new Panel.Entry("Cache").open(cachePage()));
            e.add(new Panel.Entry("Now Playing").detail(hasSessionAccess() ? "Full" : "Basic").open(nowPlayingPage()));
            e.add(new Panel.Entry("About").open(aboutPage()));
            return e;
        });
    }

    private Panel.Page colourPage() {
        return new Panel.Page("Theme Colour", () -> {
            Prefs p = host.prefs();
            List<Panel.Entry> e = new ArrayList<>();
            e.add(new Panel.Entry("Colour of the Month").checked(p.colour() < 0).then(Panel.After.STAY)
                    .run(() -> { p.setColour(-1); host.changed(false); }));
            for (Object[] col : Prefs.COLOURS) {
                int rgb = (Integer) col[1];
                e.add(new Panel.Entry((String) col[0]).checked(p.colour() == rgb).then(Panel.After.STAY)
                        .run(() -> { p.setColour(rgb); host.changed(false); }));
            }
            return e;
        });
    }

    private static String colourName(int rgb) {
        if (rgb < 0) return "Of the Month";
        for (Object[] col : Prefs.COLOURS) if ((Integer) col[1] == rgb) return (String) col[0];
        return "Custom";
    }

    /** The TV's screensaver and sleep: XMB's or not, its look, and the two timers. */
    private Panel.Page tvScreensaverPage() {
        return new Panel.Page("Screensaver", () -> {
            Prefs p = host.prefs();
            boolean can = Screensaver.canChange(c);
            List<Panel.Entry> e = new ArrayList<>();
            e.add(new Panel.Entry("Preview").run(host::previewScreensaver));
            e.add(new Panel.Entry("Use XMB Screensaver").checked(Screensaver.isOurs(c)).then(Panel.After.STAY)
                    .run(() -> { if (needAdb(can)) Screensaver.setOurs(c, !Screensaver.isOurs(c)); }));
            boolean art = p.screensaverStyle().equals(Prefs.SCREENSAVER_ARTWORK);
            e.add(new Panel.Entry("Style").detail(art ? "Artwork" : "Waves").open(choice("Style",
                    new String[] {"Artwork from Jellyfin", "Waves"}, () -> art ? 0 : 1,
                    i -> p.setScreensaverStyle(i == 0 ? Prefs.SCREENSAVER_ARTWORK : Prefs.SCREENSAVER_WAVES))));
            e.add(new Panel.Entry("Clock").checked(p.screensaverClock()).then(Panel.After.STAY)
                    .run(() -> p.setScreensaverClock(!p.screensaverClock())));
            long start = Screensaver.startAfterMs(c), delay = Screensaver.sleepDelayMs(c);
            long[] starts = {60_000, 300_000, 600_000, 900_000, 1_800_000, 3_600_000};
            long[] delays = {900_000, 1_800_000, 3_600_000, 7_200_000, 14_400_000, 28_800_000};
            e.add(new Panel.Entry("Start After").detail(Screensaver.duration(start)).open(timePage("Start After", starts,
                    () -> Screensaver.startAfterMs(c),
                    ms -> { if (needAdb(can)) Screensaver.setTimes(c, ms, Math.max(0, Screensaver.sleepDelayMs(c))); })));
            e.add(new Panel.Entry("Then Sleep After").detail(Screensaver.duration(delay)).open(timePage("Then Sleep After", delays,
                    () -> Screensaver.sleepDelayMs(c),
                    ms -> { if (needAdb(can)) Screensaver.setTimes(c, Screensaver.startAfterMs(c), ms); })));
            e.add(new Panel.Entry("Dim XMB After").detail(minutes(p.screensaverMinutes())).open(dimPage()));
            if (!can) e.add(new Panel.Entry("Timers need ADB: see the README").then(Panel.After.STAY));
            return e;
        });
    }

    private boolean needAdb(boolean can) {
        if (!can) host.toast("Grant XMB the settings permissions over ADB first (docs/install.md)");
        return can;
    }

    private Panel.Page timePage(String title, long[] options, java.util.function.LongSupplier current,
                                java.util.function.LongConsumer pick) {
        return new Panel.Page(title, () -> {
            List<Panel.Entry> e = new ArrayList<>();
            for (long ms : options) {
                e.add(new Panel.Entry(Screensaver.duration(ms)).checked(current.getAsLong() == ms).then(Panel.After.BACK)
                        .run(() -> pick.accept(ms)));
            }
            return e;
        });
    }

    private Panel.Page dimPage() {
        return new Panel.Page("Dim XMB After", () -> {
            Prefs p = host.prefs();
            List<Panel.Entry> e = new ArrayList<>();
            for (int m : Prefs.SCREENSAVER_MINUTES) {
                e.add(new Panel.Entry(m == 0 ? "Never" : minutes(m)).checked(p.screensaverMinutes() == m)
                        .then(Panel.After.BACK).run(() -> { p.setScreensaverMinutes(m); host.changed(false); }));
            }
            return e;
        });
    }

    private static String minutes(int m) {
        return m == 0 ? "Off" : m == 1 ? "1 minute" : m + " minutes";
    }

    private Panel.Page startPage() {
        return new Panel.Page("Start On", () -> {
            Prefs p = host.prefs();
            List<Panel.Entry> e = new ArrayList<>();
            e.add(new Panel.Entry("Automatic").detail("Watch, else Video")
                    .checked(Prefs.START_AUTO.equals(p.startColumn())).then(Panel.After.BACK)
                    .run(() -> p.setStartColumn(Prefs.START_AUTO)));
            for (String col : Catalog.COLUMNS) {
                e.add(new Panel.Entry(col).checked(col.equals(p.startColumn())).then(Panel.After.BACK)
                        .run(() -> p.setStartColumn(col)));
            }
            return e;
        });
    }

    private static String startName(String s) {
        return Prefs.START_AUTO.equals(s) ? "Automatic" : s;
    }

    private Panel.Page columnsPage() {
        return new Panel.Page("Columns", () -> {
            Prefs p = host.prefs();
            Set<String> hidden = p.hiddenColumns();
            List<Panel.Entry> e = new ArrayList<>();
            for (String col : Catalog.COLUMNS) {
                if (col.equals(Catalog.SETTINGS)) continue;   // always there: it's the way back here
                boolean shown = !hidden.contains(col);
                e.add(new Panel.Entry(col).checked(shown).then(Panel.After.STAY)
                        .run(() -> { p.setColumnHidden(col, shown); host.changed(true); }));
            }
            return e;
        });
    }

    /** Each column, left to right: OK picks one up, Up/Down move it, OK puts it down. */
    private Panel.Page columnOrderPage() {
        return new Panel.Page("Column Order", () -> {
            List<Panel.Entry> e = new ArrayList<>();
            for (String col : host.prefs().columnOrder()) e.add(new Panel.Entry(col));
            return e;
        }).movable((from, to) -> {
            List<String> order = host.prefs().columnOrder();
            order.add(to, order.remove(from));
            host.prefs().setColumnOrder(order);
            host.changed(true);   // the cross bar follows as it moves
        });
    }

    private Panel.Page hiddenAppsPage() {
        return new Panel.Page("Hidden Apps", () -> {
            Prefs p = host.prefs();
            PackageManager pm = c.getPackageManager();
            List<Panel.Entry> e = new ArrayList<>();
            for (String pkg : p.hiddenApps()) {
                String label = pkg;
                try {
                    label = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
                } catch (PackageManager.NameNotFoundException ignored) {
                }
                e.add(new Panel.Entry(label).detail("Show").then(Panel.After.STAY)
                        .run(() -> { p.setAppHidden(pkg, false); host.changed(true); }));
            }
            return e;
        });
    }

    private Panel.Page hiddenChannelsPage() {
        return new Panel.Page("Hidden Channels", () -> {
            Prefs p = host.prefs();
            Set<String> hidden = p.hiddenChannels();
            List<Panel.Entry> e = new ArrayList<>();
            Feeds.Snapshot s = host.snapshot();
            if (s == null) return e;
            for (Feeds.Channel ch : s.channels) {
                if (!hidden.contains(String.valueOf(ch.id))) continue;
                e.add(new Panel.Entry(ch.name).detail("Show").then(Panel.After.STAY)
                        .run(() -> { p.setChannelHidden(ch.id, false); host.changed(true); }));
            }
            return e;
        });
    }

    private Panel.Page usersPage() {
        return new Panel.Page("Jellyfin User", () -> {
            List<Panel.Entry> e = new ArrayList<>();
            JSONArray users = Jellyfin.cachedUsers(c);
            String current = Jellyfin.currentUserId(c);
            for (int i = 0; i < users.length(); i++) {
                JSONObject u = users.optJSONObject(i);
                if (u == null) continue;
                String id = u.optString("Id");
                e.add(new Panel.Entry(u.optString("Name")).checked(id.equals(current)).then(Panel.After.BACK)
                        .run(() -> { Jellyfin.pickUser(c, id); host.feeds().refreshNow(); }));
            }
            if (e.isEmpty()) e.add(new Panel.Entry("Not set up").detail("See the README").then(Panel.After.BACK));
            return e;
        });
    }

    private String userName() {
        JSONArray users = Jellyfin.cachedUsers(c);
        String current = Jellyfin.currentUserId(c);
        for (int i = 0; i < users.length(); i++) {
            JSONObject u = users.optJSONObject(i);
            if (u != null && u.optString("Id").equals(current)) return u.optString("Name");
        }
        return "Not set up";
    }

    private Panel.Page signInPage() {
        return new Panel.Page("Sign In", () -> {
            List<Panel.Entry> e = new ArrayList<>();
            e.add(new Panel.Entry("Jellyfin").detail(host(Jellyfin.savedUrl(c, "jellyfin.json")))
                    .run(() -> host.signIn("jellyfin")));
            e.add(new Panel.Entry("Navidrome").detail(host(Jellyfin.savedUrl(c, "navidrome.json")))
                    .run(() -> host.signIn("navidrome")));
            return e;
        });
    }

    /** The server's name for a settings row: "navi.example.com", or "Not signed in". */
    private static String host(String url) {
        if (url == null) return "Not signed in";
        String h = Uri.parse(url).getHost();
        return h == null ? url : h;
    }

    private Panel.Page cachePage() {
        return new Panel.Page("Cache", () -> {
            Prefs p = host.prefs();
            List<Panel.Entry> e = new ArrayList<>();
            e.add(new Panel.Entry("Remember Music Folders").checked(p.cacheFolders()).then(Panel.After.STAY)
                    .run(() -> p.setCacheFolders(!p.cacheFolders())));
            int ahead = p.songsAhead();
            e.add(new Panel.Entry("Download Songs Ahead").detail(ahead == 0 ? "Off" : ahead == 1 ? "Next song" : "Next " + ahead)
                    .open(choice("Download Songs Ahead", new String[] {"Off", "Next song", "Next 3 songs"},
                            () -> p.songsAhead() == 0 ? 0 : p.songsAhead() == 1 ? 1 : 2,
                            i -> p.setSongsAhead(new int[] {0, 1, 3}[i]))));
            int[] sizes = {250, 500, 1000, 2000};
            String[] labels = {"250 MB", "500 MB", "1 GB", "2 GB"};
            int current = 1;
            for (int i = 0; i < sizes.length; i++) if (sizes[i] == p.songsLimitMb()) current = i;
            int cur = current;
            e.add(new Panel.Entry("Room for Songs").detail(labels[current])
                    .open(choice("Room for Songs", labels, () -> cur, i -> p.setSongsLimitMb(sizes[i]))));
            long mb = MusicCache.size(c) / (1024 * 1024);
            e.add(new Panel.Entry("Clear Cache").detail(mb + " MB").then(Panel.After.STAY).run(() -> {
                new Thread(() -> MusicCache.clear(c)).start();
                host.toast("Cache cleared");
            }));
            return e;
        });
    }

    private Panel.Page libraryPage() {
        return new Panel.Page("Music Library", () -> {
            Prefs p = host.prefs();
            List<Panel.Entry> e = new ArrayList<>();
            boolean jf = JellyfinLibrary.load(c) != null, nd = NavidromeLibrary.load(c) != null;
            String current = libraryName();
            if (jf) e.add(new Panel.Entry("Jellyfin").checked(current.equals("Jellyfin")).then(Panel.After.BACK)
                    .run(() -> { p.setMusicLibrary("jellyfin"); host.changed(true); }));
            if (nd) e.add(new Panel.Entry("Navidrome").detail("Scrobbles to Last.fm").checked(current.equals("Navidrome"))
                    .then(Panel.After.BACK).run(() -> { p.setMusicLibrary("navidrome"); host.changed(true); }));
            if (!nd) e.add(new Panel.Entry("Navidrome: not set up").detail("See the README").then(Panel.After.BACK));
            return e;
        });
    }

    private String libraryName() {
        Library lib = Library.current(c);
        return lib == null ? "Not set up" : lib.name();
    }

    private Panel.Page nowPlayingPage() {
        return new Panel.Page("Now Playing", () -> {
            List<Panel.Entry> e = new ArrayList<>();
            if (hasSessionAccess()) {
                e.add(new Panel.Entry("Titles and controls for every app").then(Panel.After.BACK));
            } else {
                e.add(new Panel.Entry("Basic: guesses the app").then(Panel.After.BACK));
                e.add(new Panel.Entry("For titles and controls, run:").then(Panel.After.BACK));
                e.add(new Panel.Entry("adb shell cmd notification").then(Panel.After.BACK));
                e.add(new Panel.Entry("  allow_listener com.oso.xmbhome/").then(Panel.After.BACK));
                e.add(new Panel.Entry("  com.oso.xmbhome.MediaListener").then(Panel.After.BACK));
            }
            return e;
        });
    }

    private boolean hasSessionAccess() {
        String enabled = Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners");
        return enabled != null && enabled.contains(c.getPackageName() + "/");
    }

    private Panel.Page aboutPage() {
        return new Panel.Page("About", () -> {
            List<Panel.Entry> e = new ArrayList<>();
            e.add(new Panel.Entry("This fork").detail("by Ad-archer").then(Panel.After.BACK));
            e.add(new Panel.Entry("ad-archer/xmb-androidtv").detail("GitHub").then(Panel.After.BACK));
            e.add(new Panel.Entry("Jellyfin, QuasiTV, music").then(Panel.After.BACK));
            e.add(new Panel.Entry("Based on XMB Home").detail("by amachador").then(Panel.After.BACK));
            e.add(new Panel.Entry("amachador/xmb-home").detail("GitHub").then(Panel.After.BACK));
            e.add(new Panel.Entry("Icons by sah4pok (CC BY 4.0)").then(Panel.After.BACK));
            e.add(new Panel.Entry("Not affiliated with Sony").then(Panel.After.BACK));
            return e;
        });
    }

    /** A page of mutually exclusive choices; picking one goes back to the list of settings. */
    private Panel.Page choice(String title, String[] labels, java.util.function.IntSupplier current,
                              java.util.function.IntConsumer pick) {
        return new Panel.Page(title, () -> {
            List<Panel.Entry> e = new ArrayList<>();
            for (int i = 0; i < labels.length; i++) {
                int n = i;
                e.add(new Panel.Entry(labels[i]).checked(current.getAsInt() == i).then(Panel.After.BACK)
                        .run(() -> { pick.accept(n); host.changed(false); }));
            }
            return e;
        });
    }

    private static String count(int n) {
        return n == 0 ? "None" : String.valueOf(n);
    }

    // ---------------------------------------------------------------- Options (△)

    /** The Options menu for an item, or null if it has none. */
    Panel.Page options(Catalog.Category col, Catalog.Item it) {
        switch (it.kind) {
            case APP: return appOptions(col, it);
            case SHOW: return showOptions(it);
            case CHANNEL: return channelOptions(it);
            case MUSIC: return musicOptions(it);
            case NOW_PLAYING: return nowPlayingOptions(it);
            case XMB_SETTINGS: return settings();
            default: return null;
        }
    }

    private Panel.Page appOptions(Catalog.Category col, Catalog.Item it) {
        return new Panel.Page(it.title, () -> {
            List<Panel.Entry> e = new ArrayList<>();
            e.add(new Panel.Entry("Open").run(() -> host.open(it)));
            if (!col.name.equals(Catalog.INPUTS)) {
                e.add(new Panel.Entry("Move Up").then(Panel.After.STAY).run(() -> host.move(it, -1)));
                e.add(new Panel.Entry("Move Down").then(Panel.After.STAY).run(() -> host.move(it, 1)));
                e.add(new Panel.Entry("Hide").run(() -> {
                    host.prefs().setAppHidden(it.pkg, true);
                    host.changed(true);
                    host.toast(it.title + " hidden. Show it again in XMB Settings.");
                }));
            }
            e.add(new Panel.Entry("App Info").run(() -> {
                try {
                    c.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + it.pkg))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (android.content.ActivityNotFoundException ex) {
                    host.toast("No app info on this TV");
                }
            }));
            return e;
        });
    }

    private Panel.Page showOptions(Catalog.Item it) {
        return new Panel.Page(it.title, () -> {
            List<Panel.Entry> e = new ArrayList<>();
            e.add(new Panel.Entry("Open").run(() -> host.open(it)));
            if (it.seriesId != null) {
                e.add(new Panel.Entry("Go to Show").run(() -> {
                    Catalog.Item show = new Catalog.Item();
                    show.title = it.title;
                    show.pkg = Feeds.JELLYFIN;
                    show.intent = Catalog.jellyfinItem(it.seriesId);
                    host.open(show);
                }));
            }
            e.add(new Panel.Entry("Mark as Watched").run(() -> server(jf -> {
                try { return jf.setPlayed(it.id, true); } catch (JSONException ex) { return false; }
            })));
            if (it.sub != null && it.sub.contains("min left")) {
                e.add(new Panel.Entry("Remove from Continue Watching").run(() -> server(jf -> {
                    try { return jf.clearProgress(it.id); } catch (JSONException ex) { return false; }
                })));
            }
            return e;
        });
    }

    private void server(java.util.function.Predicate<Jellyfin> action) {
        host.feeds().serverAction(action, () -> host.toast("Couldn't reach Jellyfin"));
    }

    private Panel.Page channelOptions(Catalog.Item it) {
        long id = Long.parseLong(it.id);
        return new Panel.Page(it.title, () -> {
            Prefs p = host.prefs();
            boolean fav = p.favouriteChannels().contains(it.id);
            List<Panel.Entry> e = new ArrayList<>();
            e.add(new Panel.Entry("Watch").run(() -> host.open(it)));
            e.add(new Panel.Entry(fav ? "Remove from Favourites" : "Add to Favourites")
                    .run(() -> { p.setChannelFavourite(id, !fav); host.changed(true); }));
            e.add(new Panel.Entry("Hide Channel").run(() -> {
                p.setChannelHidden(id, true);
                host.changed(true);
                host.toast(it.title + " hidden. Show it again in XMB Settings.");
            }));
            return e;
        });
    }

    private Panel.Page musicOptions(Catalog.Item it) {
        Library.Entry en = it.entry;
        switch (en.kind) {
            case ALBUM:
            case PLAYLIST:
            case ARTIST:
                return new Panel.Page(it.title, () -> {
                    List<Panel.Entry> e = new ArrayList<>();
                    e.add(new Panel.Entry("Play").run(() -> { MusicService.play(c, en, false); host.showPlayer(); }));
                    e.add(new Panel.Entry("Shuffle").run(() -> { MusicService.play(c, en, true); host.showPlayer(); }));
                    e.add(new Panel.Entry("Open").run(() -> host.openFolder(en)));
                    return e;
                });
            case SONG:
                return new Panel.Page(it.title, () -> {
                    List<Panel.Entry> e = new ArrayList<>();
                    e.add(new Panel.Entry("Play").run(() -> host.open(it)));
                    if (en.track.albumId != null) {
                        e.add(new Panel.Entry("Go to Album").run(() ->
                                host.openFolder(new Library.Entry(Library.Kind.ALBUM, en.track.albumId, en.track.album))));
                    }
                    return e;
                });
            default:
                return null;
        }
    }

    private Panel.Page nowPlayingOptions(Catalog.Item it) {
        return new Panel.Page(it.title, () -> {
            List<Panel.Entry> e = new ArrayList<>();
            boolean mine = c.getPackageName().equals(it.pkg);
            if (mine) {
                MusicService.State ms = MusicService.state();
                e.add(new Panel.Entry("Open Player").run(host::showPlayer));
                e.add(new Panel.Entry("Shuffle").checked(ms.shuffle).then(Panel.After.STAY)
                        .run(() -> MusicService.command(c, MusicService.CMD_SHUFFLE)));
                e.add(new Panel.Entry("Repeat").detail(new String[] {"Off", "All", "One"}[ms.repeat]).then(Panel.After.STAY)
                        .run(() -> MusicService.command(c, MusicService.CMD_REPEAT)));
            }
            MediaController mc = controller();
            PlaybackState st = mc == null ? null : mc.getPlaybackState();
            boolean playing = st != null && st.getState() == PlaybackState.STATE_PLAYING;
            e.add(new Panel.Entry(playing ? "Pause" : "Play").then(Panel.After.STAY).run(() -> {
                MediaController m = controller();
                if (m == null) return;
                if (playing) m.getTransportControls().pause(); else m.getTransportControls().play();
            }));
            e.add(new Panel.Entry("Next").then(Panel.After.STAY).run(() -> {
                MediaController m = controller();
                if (m != null) m.getTransportControls().skipToNext();
            }));
            e.add(new Panel.Entry("Previous").then(Panel.After.STAY).run(() -> {
                MediaController m = controller();
                if (m != null) m.getTransportControls().skipToPrevious();
            }));
            e.add(new Panel.Entry("Stop").run(() -> {
                MediaController m = controller();
                if (m != null) m.getTransportControls().stop();
            }));
            if (!mine && it.pkg != null) {
                Intent open = c.getPackageManager().getLeanbackLaunchIntentForPackage(it.pkg);
                if (open != null) {
                    e.add(new Panel.Entry("Open App").run(() -> {
                        Catalog.Item app = new Catalog.Item();
                        app.title = it.title;
                        app.pkg = it.pkg;
                        app.intent = open;
                        host.open(app);
                    }));
                }
            }
            return e;
        });
    }

    /** The session behind the Now Playing card, as it is now (it may have changed under the menu). */
    private MediaController controller() {
        NowPlaying.Info np = MainActivity.lastNowPlaying;
        return np == null ? null : np.controller;
    }
}
