package com.oso.xmbhome;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * What the Music column keeps on the TV so it never waits twice: each folder's contents (shown at
 * once, then quietly brought up to date) and, if asked in XMB Settings, the next songs in the queue,
 * downloaded while the current one plays so they start without buffering. Songs are kept up to the
 * size set in XMB Settings, the least recently played going first. Blocking: never on the main thread.
 */
final class MusicCache {
    private static final String TAG = "XmbMusicCache";

    private MusicCache() {}

    private static File dir(Context c, String name) {
        File d = new File(c.getCacheDir(), name);
        d.mkdirs();
        return d;
    }

    // ---------------------------------------------------------------- folders

    private static File folderFile(Context c, String key) {
        return new File(dir(c, "folders"), Integer.toHexString(key.hashCode()) + ".json");
    }

    /** The folder as it was last seen, or null. */
    static String readFolder(Context c, String key) {
        File f = folderFile(c, key);
        if (!f.exists()) return null;
        try (InputStream in = new FileInputStream(f)) {
            return new String(Jellyfin.read(in), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    static void writeFolder(Context c, String key, String json) {
        try {
            Jellyfin.write(folderFile(c, key), json);
        } catch (IOException e) {
            Log.w(TAG, "folder", e);
        }
    }

    static String toJson(List<Library.Entry> list) {
        JSONArray a = new JSONArray();
        try {
            for (Library.Entry e : list) a.put(entryJson(e));
        } catch (JSONException ignored) {
        }
        return a.toString();
    }

    static List<Library.Entry> fromJson(String json) {
        List<Library.Entry> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(json);
            for (int i = 0; i < a.length(); i++) out.add(entry(a.getJSONObject(i)));
        } catch (JSONException | IllegalArgumentException e) {
            return null;   // written by an older XMB: ask the server instead
        }
        return out;
    }

    private static JSONObject entryJson(Library.Entry e) throws JSONException {
        JSONObject o = new JSONObject().put("kind", e.kind.name()).put("id", e.id).put("title", e.title)
                .putOpt("sub", e.sub).putOpt("image", e.image);
        if (e.target != null) o.put("target", entryJson(e.target));
        if (e.track != null) {
            Library.Track t = e.track;
            o.put("track", new JSONObject().put("id", t.id).putOpt("title", t.title).putOpt("artist", t.artist)
                    .putOpt("album", t.album).putOpt("albumId", t.albumId).putOpt("image", t.image)
                    .put("ms", t.durationMs));
        }
        return o;
    }

    private static Library.Entry entry(JSONObject o) throws JSONException {
        Library.Entry e = new Library.Entry(Library.Kind.valueOf(o.getString("kind")), o.getString("id"), o.optString("title"));
        e.sub = o.optString("sub", null);
        e.image = o.optString("image", null);
        if (o.has("target")) e.target = entry(o.getJSONObject("target"));
        JSONObject t = o.optJSONObject("track");
        if (t != null) {
            Library.Track tr = new Library.Track();
            tr.id = t.getString("id");
            tr.title = t.optString("title", null);
            tr.artist = t.optString("artist", null);
            tr.album = t.optString("album", null);
            tr.albumId = t.optString("albumId", null);
            tr.image = t.optString("image", null);
            tr.durationMs = t.optLong("ms");
            e.track = tr;
        }
        return e;
    }

    // ---------------------------------------------------------------- songs

    private static File songFile(Context c, String id) {
        return new File(dir(c, "songs"), Integer.toHexString(id.hashCode()) + ".audio");
    }

    /** The song, if it's been downloaded in full; marked as just used. */
    static File song(Context c, Library.Track t) {
        File f = songFile(c, t.id);
        if (!f.exists()) return null;
        f.setLastModified(System.currentTimeMillis());
        return f;
    }

    /** Downloads a song for later, unless it's here already; then trims to the size allowed. */
    static void download(Context c, Library lib, Library.Track t, long limitBytes) {
        File done = songFile(c, t.id);
        if (done.exists() || limitBytes <= 0) return;
        File part = new File(done.getPath() + ".part");
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(lib.download(t).toString()).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(20000);
            for (Map.Entry<String, String> h : lib.streamHeaders().entrySet()) conn.setRequestProperty(h.getKey(), h.getValue());
            if (conn.getResponseCode() != 200) return;
            try (InputStream in = conn.getInputStream(); OutputStream out = new FileOutputStream(part)) {
                byte[] buf = new byte[65536];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            }
            if (!part.renameTo(done)) part.delete();
            trim(c, limitBytes);
        } catch (IOException e) {
            part.delete();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** Oldest-played songs go first until the rest fit. */
    static void trim(Context c, long limitBytes) {
        File[] files = dir(c, "songs").listFiles();
        if (files == null) return;
        Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        long total = 0;
        for (File f : files) {
            total += f.length();
            if (total > limitBytes) f.delete();
        }
    }

    /** Everything kept: songs, folders and pictures, in bytes. */
    static long size(Context c) {
        long total = 0;
        for (String d : new String[] {"songs", "folders", "thumbs"}) {
            File[] files = dir(c, d).listFiles();
            if (files != null) for (File f : files) total += f.length();
        }
        return total;
    }

    static void clear(Context c) {
        for (String d : new String[] {"songs", "folders", "thumbs"}) {
            File[] files = dir(c, d).listFiles();
            if (files != null) for (File f : files) f.delete();
        }
    }
}
