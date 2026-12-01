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

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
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
 * What to watch: Continue Watching, Next Up and Recently Added from a Jellyfin server, and the
 * channels QuasiTV serves on its local admin port. Fetched off the main thread; the last good
 * answer is kept on disk so Home has something to show before the network answers, and while
 * QuasiTV (whose server only runs with the app) is closed.
 *
 * Jellyfin is set up by pushing a file over ADB, so the API key never goes into the APK:
 * adb push jellyfin.json /sdcard/Android/data/com.oso.xmbhome/files/jellyfin.json
 * with {"url": "http://server:8096", "key": "<API key>", "user": "<user name>"}.
 */
final class Feeds {
    static final String JELLYFIN = "org.jellyfin.androidtv";
    static final String JELLYFIN_START = "org.jellyfin.androidtv.ui.startup.StartupActivity";
    static final String QUASI_PKG = "gonemad.quasi.tv";
    private static final String QUASI_URL = "http://127.0.0.1:26988";
    private static final String TAG = "XmbFeeds";
    private static final long REFRESH_GAP_MS = 30_000;
    private static final int PER_ROW = 10, THUMB_W = 192, THUMB_H = 108;   // 96x54 dp at 2x
    private static final long TICKS_PER_MINUTE = 600_000_000L;
    private static final long THUMB_MAX_AGE_MS = 7L * 24 * 3600 * 1000;

    static final class Show {
        String id, title, sub, image;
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
        worker.execute(() -> publish(prefs.getString("shows", "[]"), prefs.getString("channels", "[]")));
    }

    /** Ask both sources again, at most every 30 s; Home calls this each time it comes back. */
    void refresh() {
        long now = SystemClock.uptimeMillis();
        if (lastRefresh != 0 && now - lastRefresh < REFRESH_GAP_MS) return;
        lastRefresh = now;
        worker.execute(() -> {
            pruneThumbs();
            JSONObject cfg = config();
            String shows = fetchJellyfin(cfg), channels = fetchQuasi(cfg);
            SharedPreferences.Editor e = prefs.edit();
            if (shows != null) e.putString("shows", shows);
            if (channels != null) e.putString("channels", channels);
            e.apply();
            publish(shows != null ? shows : prefs.getString("shows", "[]"),
                    channels != null ? channels : prefs.getString("channels", "[]"));
        });
    }

    /** Builds a snapshot from the stored JSON and hands it over, unless nothing changed. */
    private void publish(String showsJson, String channelsJson) {
        String all = showsJson + channelsJson;
        if (all.equals(lastJson)) return;
        lastJson = all;
        Snapshot s = new Snapshot();
        try {
            JSONArray a = new JSONArray(showsJson);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Show sh = new Show();
                sh.id = o.getString("id");
                sh.title = o.getString("title");
                sh.sub = o.optString("sub", null);
                sh.image = o.optString("image", null);
                s.shows.add(sh);
                Bitmap b = thumb(sh.image);
                if (b != null) s.thumbs.put(sh.image, b);
            }
            JSONArray c = new JSONArray(channelsJson);
            for (int i = 0; i < c.length(); i++) {
                JSONObject o = c.getJSONObject(i);
                Channel ch = new Channel();
                ch.id = o.getLong("id");
                ch.name = o.getString("name");
                ch.sub = o.optString("sub", null);
                ch.image = o.optString("image", null);
                s.channels.add(ch);
                Bitmap b = thumb(ch.image);
                if (b != null) s.thumbs.put(ch.image, b);
            }
        } catch (JSONException e) {
            Log.w(TAG, "Bad cached feed", e);
        }
        main.post(() -> listener.onFeeds(s));
    }

    // ---------------------------------------------------------------- QuasiTV

    /**
     * QuasiTV's channel list, by name as its guide shows them; null if QuasiTV isn't running.
     * QuasiTV has no channel logos, but it lists what each channel plays by Jellyfin id, so a
     * channel is pictured by one of its shows, a different one each day.
     */
    private String fetchQuasi(JSONObject cfg) {
        String body = get(QUASI_URL + "/channels/nonhidden", null);
        if (body == null) return null;
        String jellyfin = cfg == null ? null : cfg.optString("url").replaceAll("/+$", "");
        int day = java.time.LocalDate.now().getDayOfYear();
        try {
            JSONArray in = new JSONArray(body);
            List<JSONObject> list = new ArrayList<>();
            for (int i = 0; i < in.length(); i++) {
                JSONObject o = in.getJSONObject(i);
                if (o.optBoolean("hidden")) continue;
                long id = o.getLong("id");
                JSONObject ch = new JSONObject().put("id", id).put("name", o.getString("name"));
                String items = get(QUASI_URL + "/channel/" + id, null);
                if (items != null) describe(ch, new JSONArray(items), jellyfin, day);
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
    private void describe(JSONObject ch, JSONArray items, String jellyfin, int day) throws JSONException {
        int n = items.length();
        if (n == 0) return;
        List<String> shows = new ArrayList<>();
        for (int i = 0; i < n && shows.size() < 4; i++) {
            JSONObject it = items.getJSONObject(i);
            if (it.optString("item_type").equals("show")) shows.add(it.optString("name"));
        }
        if (shows.isEmpty()) ch.put("sub", n + (n == 1 ? " movie" : " movies"));
        else ch.put("sub", String.join(", ", shows) + (n > shows.size() ? ", …" : ""));
        if (jellyfin == null) return;
        // Thumbs are wide with the title on them, like a channel card; a backdrop will do.
        for (int k = 0; k < Math.min(3, n); k++) {
            String item = items.getJSONObject((day + k) % n).optString("id");
            for (String type : new String[] {"Thumb", "Backdrop"}) {
                String url = jellyfin + "/Items/" + item + "/Images/" + type
                        + "?fillWidth=" + THUMB_W * 2 + "&fillHeight=" + THUMB_H * 2 + "&quality=85";
                cacheThumb(url);
                if (thumbFile(url).exists()) {
                    ch.put("image", url);
                    return;
                }
            }
        }
    }

    // ---------------------------------------------------------------- Jellyfin

    /** Continue Watching, then Next Up, then Recently Added; null if the server can't be reached. */
    private String fetchJellyfin(JSONObject cfg) {
        if (cfg == null) return "[]";
        String base = cfg.optString("url").replaceAll("/+$", ""), key = cfg.optString("key");
        try {
            String user = userId(base, key, cfg.optString("user"));
            if (user == null) return null;
            List<JSONObject> out = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            String fields = "&fields=ParentId&enableImageTypes=Primary,Thumb,Backdrop&enableUserData=true";
            // Jellyfin 10.9 moved the per-user routes under /UserItems and /Items; older servers
            // only have the /Users/{id}/... form.
            JSONObject resume = json(getFirst(key,
                    base + "/UserItems/Resume?userId=" + user + "&limit=" + PER_ROW + "&mediaTypes=Video" + fields,
                    base + "/Users/" + user + "/Items/Resume?limit=" + PER_ROW + "&mediaTypes=Video" + fields));
            JSONObject next = json(get(base + "/Shows/NextUp?userId=" + user + "&limit=" + PER_ROW
                    + "&enableResumable=false" + fields, key));
            String latestBody = getFirst(key,
                    base + "/Items/Latest?userId=" + user + "&limit=" + PER_ROW + "&includeItemTypes=Movie,Episode" + fields,
                    base + "/Users/" + user + "/Items/Latest?limit=" + PER_ROW + "&includeItemTypes=Movie,Episode" + fields);
            if (resume == null && next == null && latestBody == null) return null;
            add(out, seen, resume == null ? null : resume.optJSONArray("Items"), base, "resume");
            add(out, seen, next == null ? null : next.optJSONArray("Items"), base, "next");
            add(out, seen, latestBody == null ? null : new JSONArray(latestBody), base, "new");
            for (JSONObject o : out) cacheThumb(o.optString("image", null));
            return new JSONArray(out).toString();
        } catch (JSONException e) {
            Log.w(TAG, "Jellyfin", e);
            return null;
        }
    }

    private JSONObject config() {
        File f = new File(context.getExternalFilesDir(null), "jellyfin.json");
        if (!f.exists()) return null;
        try (InputStream in = new FileInputStream(f)) {
            JSONObject o = new JSONObject(new String(read(in), StandardCharsets.UTF_8));
            return o.has("url") && o.has("key") ? o : null;
        } catch (IOException | JSONException e) {
            Log.w(TAG, "Bad jellyfin.json", e);
            return null;
        }
    }

    private String userId(String base, String key, String name) throws JSONException {
        String cached = prefs.getString("user_id", null);
        String cachedFor = prefs.getString("user_for", "");
        if (cached != null && cachedFor.equals(base + "|" + name)) return cached;
        String body = get(base + "/Users", key);
        if (body == null) return null;
        JSONArray users = new JSONArray(body);
        String id = null;
        for (int i = 0; i < users.length(); i++) {
            JSONObject u = users.getJSONObject(i);
            if (id == null || u.optString("Name").equalsIgnoreCase(name)) id = u.optString("Id");
            if (u.optString("Name").equalsIgnoreCase(name)) break;
        }
        if (id != null) prefs.edit().putString("user_id", id).putString("user_for", base + "|" + name).apply();
        return id;
    }

    /** One row per item; an episode stands for its series, so a show appears only once. */
    private static void add(List<JSONObject> out, Set<String> seen, JSONArray items, String base, String kind)
            throws JSONException {
        if (items == null) return;
        for (int i = 0; i < items.length(); i++) {
            JSONObject it = items.getJSONObject(i);
            String type = it.optString("Type");
            boolean episode = type.equals("Episode");
            String series = it.optString("SeriesId", "");
            String dedupe = !series.isEmpty() ? series : it.getString("Id");
            if (!seen.add(dedupe)) continue;
            JSONObject o = new JSONObject();
            o.put("id", it.getString("Id"));
            // Episodes and seasons go by their show's name; the episode is in the subtitle.
            o.put("title", it.optString("SeriesName", it.optString("Name")));
            o.put("sub", subtitle(it, episode, kind));
            String image = image(it, base);
            if (image != null) o.put("image", image);
            out.add(o);
        }
    }

    private static String subtitle(JSONObject it, boolean episode, String kind) {
        List<String> parts = new ArrayList<>();
        if (kind.equals("next")) parts.add("Next");
        if (kind.equals("new")) parts.add("New");
        if (episode) {
            if (it.has("ParentIndexNumber") && it.has("IndexNumber")) {
                parts.add("S" + it.optInt("ParentIndexNumber") + " E" + it.optInt("IndexNumber"));
            }
            parts.add(it.optString("Name"));
        } else if (it.optString("Type").equals("Season")) {
            parts.add(it.optString("Name"));
        } else if (it.has("ProductionYear")) {
            parts.add(String.valueOf(it.optInt("ProductionYear")));
        }
        JSONObject ud = it.optJSONObject("UserData");
        long run = it.optLong("RunTimeTicks"), pos = ud == null ? 0 : ud.optLong("PlaybackPositionTicks");
        if (kind.equals("resume") && run > 0 && pos > 0) {
            long left = Math.max(1, (run - pos) / TICKS_PER_MINUTE);
            parts.add(left + " min left");
        }
        return String.join(" · ", parts);
    }

    /** A 16:9 picture: the episode's still, else the show's or movie's thumb, else its backdrop. */
    private static String image(JSONObject it, String base) {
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
        return base + "/Items/" + id + "/Images/" + type + "?fillWidth=" + THUMB_W * 2 + "&fillHeight=" + THUMB_H * 2 + "&quality=85";
    }

    private static boolean nonEmpty(JSONArray a) { return a != null && a.length() > 0; }

    // ---------------------------------------------------------------- pictures

    private File thumbFile(String url) {
        return new File(thumbDir, Integer.toHexString(url.hashCode()) + ".jpg");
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
        byte[] data = getBytes(url, null);
        if (data == null) return;
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(data);
        } catch (IOException e) {
            f.delete();
        }
    }

    /** Decoded at about the drawn size and cropped to 16:9, so each costs ~80 KB. */
    private Bitmap thumb(String url) {
        if (url == null) return null;
        File f = thumbFile(url);
        if (!f.exists()) return null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        if (o.outWidth <= 0) return null;
        o.inSampleSize = Math.max(1, Math.min(o.outWidth / THUMB_W, o.outHeight / THUMB_H));
        o.inJustDecodeBounds = false;
        Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
        if (b == null) return null;
        float scale = Math.max((float) THUMB_W / b.getWidth(), (float) THUMB_H / b.getHeight());
        int w = Math.round(THUMB_W / scale), h = Math.round(THUMB_H / scale);
        Bitmap crop = Bitmap.createBitmap(b, (b.getWidth() - w) / 2, (b.getHeight() - h) / 2, w, h);
        Bitmap out = Bitmap.createScaledBitmap(crop, THUMB_W, THUMB_H, true);
        if (crop != b) b.recycle();
        if (out != crop) crop.recycle();
        return out;
    }

    // ---------------------------------------------------------------- http

    private static JSONObject json(String body) throws JSONException {
        return body == null ? null : new JSONObject(body);
    }

    private static String getFirst(String key, String... urls) {
        for (String u : urls) {
            String body = get(u, key);
            if (body != null) return body;
        }
        return null;
    }

    private static String get(String url, String key) {
        byte[] b = getBytes(url, key);
        return b == null ? null : new String(b, StandardCharsets.UTF_8);
    }

    private static byte[] getBytes(String url, String key) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(4000);
            c.setReadTimeout(8000);
            // Newer servers only take the key in this header, not as X-Emby-Token or api_key.
            if (key != null) c.setRequestProperty("Authorization", "MediaBrowser Token=\"" + key + "\"");
            if (c.getResponseCode() != 200) return null;
            try (InputStream in = c.getInputStream()) {
                return read(in);
            }
        } catch (IOException e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static byte[] read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        return out.toByteArray();
    }
}
