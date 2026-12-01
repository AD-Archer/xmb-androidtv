package com.oso.xmbhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.Collator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * What to watch: Continue Watching, Next Up and Recently Added from Jellyfin, and the channels
 * QuasiTV serves on its local admin port.
 * Fetched off the main thread; the last good answer is kept on disk so Home has something to show
 * before the network answers, and while QuasiTV (whose server only runs with the app) is closed.
 */
final class Feeds {
    static final String JELLYFIN = "org.jellyfin.androidtv";
    static final String JELLYFIN_START = "org.jellyfin.androidtv.ui.startup.StartupActivity";
    static final String QUASI_PKG = "gonemad.quasi.tv";
    private static final String QUASI_URL = "http://127.0.0.1:26988";
    private static final String TAG = "XmbFeeds";
    private static final long REFRESH_GAP_MS = 30_000;
    private static final int PER_ROW = 10, THUMB_W = 192, THUMB_H = 108, SQUARE = 136;   // dp x2
    private static final long TICKS_PER_MINUTE = 600_000_000L;
    private static final long THUMB_MAX_AGE_MS = 7L * 24 * 3600 * 1000;
    private static final String[] KINDS = {"shows", "channels"};

    static final class Show {
        String id, seriesId, title, sub, image;
    }

    static final class Channel {
        long id;
        String name, sub, image;
    }

    /** One consistent set for the catalog; never changed after it is handed out. */
    static final class Snapshot {
        final List<Show> shows = new ArrayList<>();
        final List<Channel> channels = new ArrayList<>();
        final Map<String, Bitmap> thumbs = new HashMap<>();
    }

    interface Listener { void onFeeds(Snapshot s); }

    private final Context context;
    private final Listener listener;
    private final SharedPreferences prefs;
    private final File thumbDir;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private String lastJson;
    private long lastRefresh;

    Feeds(Context c, Listener l) {
        context = c.getApplicationContext();
        listener = l;
        prefs = context.getSharedPreferences("feeds", Context.MODE_PRIVATE);
        thumbDir = new File(context.getCacheDir(), "thumbs");
        thumbDir.mkdirs();
        worker.execute(this::publish);
    }

    /** Ask every source again, at most every 30 s; Home calls this each time it comes back. */
    void refresh() {
        long now = SystemClock.uptimeMillis();
        if (lastRefresh != 0 && now - lastRefresh < REFRESH_GAP_MS) return;
        refreshNow();
    }

    /** After something changed on the server (a user switch, marked watched): ask right away. */
    void refreshNow() {
        lastRefresh = SystemClock.uptimeMillis();
        worker.execute(() -> {
            pruneThumbs();
            Jellyfin jf = Jellyfin.load(context);
            String user = null;
            try {
                if (jf != null) {
                    jf.users();   // kept for the Settings page
                    user = jf.userId();
                }
            } catch (JSONException e) {
                Log.w(TAG, "Jellyfin users", e);
            }
            String[] fresh = {
                    jf == null ? "[]" : user == null ? null : fetchShows(jf, user),
                    fetchChannels(jf)};
            SharedPreferences.Editor e = prefs.edit();
            for (int i = 0; i < KINDS.length; i++) if (fresh[i] != null) e.putString(KINDS[i], fresh[i]);
            e.apply();
            publish();
        });
    }

    /** Runs a blocking Jellyfin call off the main thread, then refreshes so Home shows the result. */
    void serverAction(java.util.function.Predicate<Jellyfin> action, Runnable onFail) {
        worker.execute(() -> {
            Jellyfin jf = Jellyfin.load(context);
            boolean ok = jf != null && action.test(jf);
            if (!ok) main.post(onFail);
            else refreshNow();
        });
    }

    /** Builds a snapshot from the stored JSON and hands it over, unless nothing changed. */
    private void publish() {
        String shows = prefs.getString("shows", "[]"), channels = prefs.getString("channels", "[]");
        String all = shows + channels;
        if (all.equals(lastJson)) return;
        lastJson = all;
        Snapshot s = new Snapshot();
        try {
            JSONArray a = new JSONArray(shows);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Show sh = new Show();
                sh.id = o.getString("id");
                sh.seriesId = o.optString("series", null);
                sh.title = o.getString("title");
                sh.sub = o.optString("sub", null);
                sh.image = o.optString("image", null);
                s.shows.add(sh);
                keep(s, sh.image, false);
            }
            JSONArray c = new JSONArray(channels);
            for (int i = 0; i < c.length(); i++) {
                JSONObject o = c.getJSONObject(i);
                Channel ch = new Channel();
                ch.id = o.getLong("id");
                ch.name = o.getString("name");
                ch.sub = o.optString("sub", null);
                ch.image = o.optString("image", null);
                s.channels.add(ch);
                keep(s, ch.image, false);
            }
        } catch (JSONException e) {
            Log.w(TAG, "Bad cached feed", e);
        }
        main.post(() -> listener.onFeeds(s));
    }

    private void keep(Snapshot s, String image, boolean square) {
        Bitmap b = thumb(image, square);
        if (b != null) s.thumbs.put(image, b);
    }

    // ---------------------------------------------------------------- QuasiTV

    /**
     * QuasiTV's channel list, by name as its guide shows them; null if QuasiTV isn't running.
     * QuasiTV has no channel logos, but it lists what each channel plays by Jellyfin id, so a
     * channel is pictured by one of its shows, a different one each day.
     */
    private String fetchChannels(Jellyfin jf) {
        byte[] body = Jellyfin.fetch(QUASI_URL + "/channels/nonhidden", null);
        if (body == null) return null;
        int day = java.time.LocalDate.now().getDayOfYear();
        try {
            JSONArray in = new JSONArray(new String(body, StandardCharsets.UTF_8));
            List<JSONObject> list = new ArrayList<>();
            for (int i = 0; i < in.length(); i++) {
                JSONObject o = in.getJSONObject(i);
                if (o.optBoolean("hidden")) continue;
                long id = o.getLong("id");
                JSONObject ch = new JSONObject().put("id", id).put("name", o.getString("name"));
                byte[] items = Jellyfin.fetch(QUASI_URL + "/channel/" + id, null);
                if (items != null) describe(ch, new JSONArray(new String(items, StandardCharsets.UTF_8)), jf, day);
                list.add(ch);
            }
            Collator collator = Collator.getInstance();
            list.sort((x, y) -> collator.compare(x.optString("name"), y.optString("name")));
            return new JSONArray(list).toString();
        } catch (JSONException e) {
            Log.w(TAG, "QuasiTV channels", e);
            return null;
        }
    }

    /** "Samurai Jack, Robot Chicken, …" or "264 movies", and a picture of one of them. */
    private void describe(JSONObject ch, JSONArray items, Jellyfin jf, int day) throws JSONException {
        int n = items.length();
        if (n == 0) return;
        List<String> shows = new ArrayList<>();
        for (int i = 0; i < n && shows.size() < 4; i++) {
            JSONObject it = items.getJSONObject(i);
            if (it.optString("item_type").equals("show")) shows.add(it.optString("name"));
        }
        if (shows.isEmpty()) ch.put("sub", n + (n == 1 ? " movie" : " movies"));
        else ch.put("sub", String.join(", ", shows) + (n > shows.size() ? ", …" : ""));
        if (jf == null) return;
        // Thumbs are wide with the title on them, like a channel card; a backdrop will do.
        for (int k = 0; k < Math.min(3, n); k++) {
            String item = items.getJSONObject((day + k) % n).optString("id");
            for (String type : new String[] {"Thumb", "Backdrop"}) {
                String url = jf.url("/Items/" + item + "/Images/" + type
                        + "?fillWidth=" + THUMB_W * 2 + "&fillHeight=" + THUMB_H * 2 + "&quality=85");
                cacheThumb(url);
                if (thumbFile(url).exists()) {
                    ch.put("image", url);
                    return;
                }
            }
        }
    }

    // ---------------------------------------------------------------- Jellyfin: Watch

    /** Continue Watching, then Next Up, then Recently Added; null if the server can't be reached. */
    private String fetchShows(Jellyfin jf, String user) {
        try {
            List<JSONObject> out = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            String fields = "&fields=ParentId&enableImageTypes=Primary,Thumb,Backdrop&enableUserData=true";
            String resume = jf.getFirst(
                    "/UserItems/Resume?userId=" + user + "&limit=" + PER_ROW + "&mediaTypes=Video" + fields,
                    "/Users/" + user + "/Items/Resume?limit=" + PER_ROW + "&mediaTypes=Video" + fields);
            String next = jf.get("/Shows/NextUp?userId=" + user + "&limit=" + PER_ROW + "&enableResumable=false" + fields);
            String latest = jf.getFirst(
                    "/Items/Latest?userId=" + user + "&limit=" + PER_ROW + "&includeItemTypes=Movie,Episode" + fields,
                    "/Users/" + user + "/Items/Latest?limit=" + PER_ROW + "&includeItemTypes=Movie,Episode" + fields);
            if (resume == null && next == null && latest == null) return null;
            if (resume != null) addShows(out, seen, new JSONObject(resume).optJSONArray("Items"), jf, "resume");
            if (next != null) addShows(out, seen, new JSONObject(next).optJSONArray("Items"), jf, "next");
            if (latest != null) addShows(out, seen, new JSONArray(latest), jf, "new");
            for (JSONObject o : out) cacheThumb(o.optString("image", null));
            return new JSONArray(out).toString();
        } catch (JSONException e) {
            Log.w(TAG, "Jellyfin shows", e);
            return null;
        }
    }

    /** One row per item; an episode stands for its series, so a show appears only once. */
    private void addShows(List<JSONObject> out, Set<String> seen, JSONArray items, Jellyfin jf, String kind)
            throws JSONException {
        if (items == null) return;
        for (int i = 0; i < items.length(); i++) {
            JSONObject it = items.getJSONObject(i);
            String series = it.optString("SeriesId", "");
            if (!seen.add(!series.isEmpty() ? series : it.getString("Id"))) continue;
            JSONObject o = new JSONObject();
            o.put("id", it.getString("Id"));
            if (!series.isEmpty()) o.put("series", series);
            // Episodes and seasons go by their show's name; the episode is in the subtitle.
            o.put("title", it.optString("SeriesName", it.optString("Name")));
            o.put("sub", showSubtitle(it, kind));
            String image = wideImage(it, jf);
            if (image != null) o.put("image", image);
            out.add(o);
        }
    }

    private static String showSubtitle(JSONObject it, String kind) {
        List<String> parts = new ArrayList<>();
        if (kind.equals("next")) parts.add("Next");
        if (kind.equals("new")) parts.add("New");
        String type = it.optString("Type");
        if (type.equals("Episode")) {
            if (it.has("ParentIndexNumber") && it.has("IndexNumber")) {
                parts.add("S" + it.optInt("ParentIndexNumber") + " E" + it.optInt("IndexNumber"));
            }
            parts.add(it.optString("Name"));
        } else if (type.equals("Season")) {
            parts.add(it.optString("Name"));
        } else if (it.has("ProductionYear")) {
            parts.add(String.valueOf(it.optInt("ProductionYear")));
        }
        JSONObject ud = it.optJSONObject("UserData");
        long run = it.optLong("RunTimeTicks"), pos = ud == null ? 0 : ud.optLong("PlaybackPositionTicks");
        if (kind.equals("resume") && run > 0 && pos > 0) {
            parts.add(Math.max(1, (run - pos) / TICKS_PER_MINUTE) + " min left");
        }
        return String.join(" · ", parts);
    }

    /** A 16:9 picture: the episode's still, else the show's or movie's thumb, else its backdrop. */
    private static String wideImage(JSONObject it, Jellyfin jf) {
        JSONObject tags = it.optJSONObject("ImageTags");
        boolean episode = it.optString("Type").equals("Episode");
        String id = it.optString("Id"), type = null;
        if (episode && tags != null && tags.has("Primary")) type = "Primary";
        else if (tags != null && tags.has("Thumb")) type = "Thumb";
        else if (it.has("ParentThumbItemId")) { id = it.optString("ParentThumbItemId"); type = "Thumb"; }
        else if (nonEmpty(it.optJSONArray("BackdropImageTags"))) type = "Backdrop";
        else if (nonEmpty(it.optJSONArray("ParentBackdropImageTags"))) { id = it.optString("ParentBackdropItemId"); type = "Backdrop"; }
        else if (tags != null && tags.has("Primary")) type = "Primary";
        if (type == null) return null;
        return jf.url("/Items/" + id + "/Images/" + type + "?fillWidth=" + THUMB_W * 2 + "&fillHeight=" + THUMB_H * 2 + "&quality=85");
    }

    private static boolean nonEmpty(JSONArray a) { return a != null && a.length() > 0; }

    // ---------------------------------------------------------------- pictures

    private File thumbFile(String url) {
        return thumbFile(thumbDir, url);
    }

    private static File thumbFile(File dir, String url) {
        return new File(dir, Integer.toHexString(url.hashCode()) + ".jpg");
    }

    /** A cover for a music folder: from the same cache as the feeds', downloaded if missing. Blocks. */
    static Bitmap squareImage(Context c, String url) {
        File dir = new File(c.getCacheDir(), "thumbs");
        File f = thumbFile(dir, url);
        if (!f.exists()) {
            byte[] data = Jellyfin.fetch(url, null);
            if (data == null) return null;
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(data);
            } catch (IOException e) {
                f.delete();
                return null;
            }
        }
        return decode(f.getPath(), SQUARE, SQUARE);
    }

    /** Channel pictures change daily; drop the ones nobody has needed for a week. */
    private void pruneThumbs() {
        File[] files = thumbDir.listFiles();
        if (files == null) return;
        long cutoff = System.currentTimeMillis() - THUMB_MAX_AGE_MS;
        for (File f : files) if (f.lastModified() < cutoff) f.delete();
    }

    private void cacheThumb(String url) {
        if (url == null) return;
        File f = thumbFile(url);
        if (f.exists()) {
            f.setLastModified(System.currentTimeMillis());
            return;
        }
        byte[] data = Jellyfin.fetch(url, null);
        if (data == null) return;
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(data);
        } catch (IOException e) {
            f.delete();
        }
    }

    /** Decoded at about the drawn size and cropped to 16:9 (or square for album covers). */
    private Bitmap thumb(String url, boolean square) {
        if (url == null) return null;
        File f = thumbFile(url);
        if (!f.exists()) return null;
        return decode(f.getPath(), square ? SQUARE : THUMB_W, square ? SQUARE : THUMB_H);
    }

    static Bitmap decode(String path, int tw, int th) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, o);
        if (o.outWidth <= 0) return null;
        o.inSampleSize = Math.max(1, Math.min(o.outWidth / tw, o.outHeight / th));
        o.inJustDecodeBounds = false;
        Bitmap b = BitmapFactory.decodeFile(path, o);
        return b == null ? null : crop(b, tw, th);
    }

    static Bitmap crop(Bitmap b, int tw, int th) {
        float scale = Math.max((float) tw / b.getWidth(), (float) th / b.getHeight());
        int w = Math.min(b.getWidth(), Math.round(tw / scale)), h = Math.min(b.getHeight(), Math.round(th / scale));
        Bitmap cut = Bitmap.createBitmap(b, (b.getWidth() - w) / 2, (b.getHeight() - h) / 2, w, h);
        Bitmap out = Bitmap.createScaledBitmap(cut, tw, th, true);
        if (cut != b && cut != out) cut.recycle();
        return out;
    }
}
