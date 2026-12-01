package com.oso.xmbhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * The Jellyfin server, as one user. Set up by pushing a file over ADB, so the API key never goes
 * into the APK:
 * adb push jellyfin.json /sdcard/Android/data/com.oso.xmbhome/files/jellyfin.json
 * with {"url": "https://server", "key": "<API key>", "user": "<user name>"}.
 * Or signed in from XMB Settings with a user name and password, which saves the server's access
 * token for that user (never the password) in the same file. The user can be changed later in XMB
 * Settings. Blocking calls: never on the main thread.
 */
final class Jellyfin {
    private static final String TAG = "XmbJellyfin";
    /**
     * Every request, the music player's streams included, says the same thing about itself:
     * Navidrome keeps a player (and a Now Playing entry) per user agent, and Android's own would
     * make the player and XMB's requests two players.
     */
    static final String USER_AGENT = "xmb-androidtv/" + BuildConfig.VERSION_NAME + " (Android TV)";

    final String base, key;
    private final String userName, signedInId;
    private final SharedPreferences prefs;

    private Jellyfin(String base, String key, String userName, String signedInId, SharedPreferences prefs) {
        this.base = base;
        this.key = key;
        this.userName = userName;
        this.signedInId = signedInId;
        this.prefs = prefs;
    }

    /** The configured server, or null if there is no usable jellyfin.json. */
    static Jellyfin load(Context c) {
        File f = new File(c.getExternalFilesDir(null), "jellyfin.json");
        if (!f.exists()) return null;
        try (InputStream in = new FileInputStream(f)) {
            JSONObject o = new JSONObject(new String(read(in), StandardCharsets.UTF_8));
            if (!o.has("url") || !o.has("key")) return null;
            return new Jellyfin(o.getString("url").replaceAll("/+$", ""), o.getString("key"),
                    o.optString("user"), o.optString("userId", null), c.getSharedPreferences("feeds", Context.MODE_PRIVATE));
        } catch (IOException | JSONException e) {
            Log.w(TAG, "Bad jellyfin.json", e);
            return null;
        }
    }

    /** Newer servers only take the key in this header, not as X-Emby-Token or api_key. */
    Map<String, String> headers() {
        Map<String, String> h = new HashMap<>();
        h.put("Authorization", "MediaBrowser Token=\"" + key + "\"");
        h.put("User-Agent", USER_AGENT);
        return h;
    }

    // ---------------------------------------------------------------- users

    /** The user picked in XMB Settings, else the one named in jellyfin.json, else the first. */
    String userId() throws JSONException {
        String picked = prefs.getString("user_pick", null);
        if (picked != null) return picked;
        if (signedInId != null) return signedInId;   // signed in as a user: that's who we are
        String cached = prefs.getString("user_id", null);
        if (cached != null && prefs.getString("user_for", "").equals(base + "|" + userName)) return cached;
        JSONArray users = users();
        if (users == null) return null;
        String id = null;
        for (int i = 0; i < users.length(); i++) {
            JSONObject u = users.getJSONObject(i);
            if (id == null || u.optString("Name").equalsIgnoreCase(userName)) id = u.optString("Id");
            if (u.optString("Name").equalsIgnoreCase(userName)) break;
        }
        if (id != null) prefs.edit().putString("user_id", id).putString("user_for", base + "|" + userName).apply();
        return id;
    }

    /** All users, also kept for the Settings page (which can't wait for the network). */
    JSONArray users() throws JSONException {
        String body = get("/Users");
        if (body == null) return null;
        JSONArray users = new JSONArray(body);
        JSONArray brief = new JSONArray();
        for (int i = 0; i < users.length(); i++) {
            JSONObject u = users.getJSONObject(i);
            brief.put(new JSONObject().put("Id", u.optString("Id")).put("Name", u.optString("Name")));
        }
        prefs.edit().putString("users", brief.toString()).apply();
        return brief;
    }

    static JSONArray cachedUsers(Context c) {
        try {
            return new JSONArray(c.getSharedPreferences("feeds", Context.MODE_PRIVATE).getString("users", "[]"));
        } catch (JSONException e) {
            return new JSONArray();
        }
    }

    /** The picked user's id, or the resolved default's: which one Settings shows as chosen. */
    static String currentUserId(Context c) {
        SharedPreferences p = c.getSharedPreferences("feeds", Context.MODE_PRIVATE);
        return p.getString("user_pick", p.getString("user_id", null));
    }

    static void pickUser(Context c, String id) {
        c.getSharedPreferences("feeds", Context.MODE_PRIVATE).edit().putString("user_pick", id).apply();
    }

    /**
     * Signs in with a user name and password and keeps the server's access token for that user.
     * Returns null on success, or what went wrong. Blocks.
     */
    static String signIn(Context c, String url, String user, String password) {
        String base = url.trim().replaceAll("/+$", "");
        if (!base.startsWith("http")) base = "https://" + base;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(base + "/Users/AuthenticateByName").openConnection();
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(10000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("Authorization", "MediaBrowser Client=\"XMB Android TV\", Device=\"Android TV\", "
                    + "DeviceId=\"xmb-androidtv-" + android.provider.Settings.Secure.getString(c.getContentResolver(),
                    android.provider.Settings.Secure.ANDROID_ID) + "\", Version=\"" + BuildConfig.VERSION_NAME + "\"");
            String body = new JSONObject().put("Username", user).put("Pw", password).toString();
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body.getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            if (code == 401) return "Wrong user name or password";
            if (code != 200) return "The server said " + code;
            JSONObject r;
            try (InputStream in = conn.getInputStream()) {
                r = new JSONObject(new String(read(in), StandardCharsets.UTF_8));
            }
            JSONObject u = r.getJSONObject("User");
            JSONObject saved = new JSONObject().put("url", base).put("key", r.getString("AccessToken"))
                    .put("user", u.optString("Name")).put("userId", u.getString("Id"));
            write(new File(c.getExternalFilesDir(null), "jellyfin.json"), saved.toString());
            // A new user: forget whoever was picked or looked up before.
            c.getSharedPreferences("feeds", Context.MODE_PRIVATE).edit()
                    .remove("user_pick").remove("user_id").remove("user_for").remove("users").apply();
            return null;
        } catch (IOException e) {
            return "Can't reach " + base;
        } catch (JSONException e) {
            return "That doesn't look like a Jellyfin server";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    static void write(File f, String text) throws IOException {
        try (OutputStream out = new java.io.FileOutputStream(f)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    /** The server address set up, for the sign-in prompt to start from; null if none. */
    static String savedUrl(Context c, String file) {
        File f = new File(c.getExternalFilesDir(null), file);
        if (!f.exists()) return null;
        try (InputStream in = new FileInputStream(f)) {
            return new JSONObject(new String(read(in), StandardCharsets.UTF_8)).optString("url", null);
        } catch (IOException | JSONException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- user data

    /** Marks an item played (or not), which also takes it off Continue Watching. */
    boolean setPlayed(String itemId, boolean played) throws JSONException {
        String user = userId();
        if (user == null) return false;
        String method = played ? "POST" : "DELETE";
        return send(method, "/UserPlayedItems/" + itemId + "?userId=" + user, null)
                || send(method, "/Users/" + user + "/PlayedItems/" + itemId, null);
    }

    /** Forgets the resume point: off Continue Watching without marking it watched. */
    boolean clearProgress(String itemId) throws JSONException {
        String user = userId();
        if (user == null) return false;
        String body = "{\"PlaybackPositionTicks\":0}";
        return send("POST", "/UserItems/" + itemId + "/UserData?userId=" + user, body)
                || send("POST", "/Users/" + user + "/Items/" + itemId + "/UserData", body);
    }

    // ---------------------------------------------------------------- http

    String url(String path) { return base + path; }

    /** The first of these paths that answers: Jellyfin 10.9 moved per-user routes. */
    String getFirst(String... paths) {
        for (String p : paths) {
            String body = get(p);
            if (body != null) return body;
        }
        return null;
    }

    String get(String path) {
        byte[] b = fetch(base + path, key);
        return b == null ? null : new String(b, StandardCharsets.UTF_8);
    }

    boolean send(String method, String path, String json) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(base + path).openConnection();
            c.setRequestProperty("User-Agent", USER_AGENT);
            c.setRequestMethod(method);
            c.setConnectTimeout(4000);
            c.setReadTimeout(8000);
            c.setRequestProperty("Authorization", "MediaBrowser Token=\"" + key + "\"");
            if (json != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                try (OutputStream out = c.getOutputStream()) {
                    out.write(json.getBytes(StandardCharsets.UTF_8));
                }
            }
            int code = c.getResponseCode();
            return code >= 200 && code < 300;
        } catch (IOException e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** A GET, with the key if one is given (pictures don't need it); null unless 200. */
    static byte[] fetch(String url, String key) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestProperty("User-Agent", USER_AGENT);
            c.setConnectTimeout(4000);
            c.setReadTimeout(8000);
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

    static byte[] read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        return out.toByteArray();
    }
}
