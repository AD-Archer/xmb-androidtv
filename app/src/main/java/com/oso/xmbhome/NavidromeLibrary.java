package com.oso.xmbhome;

import android.content.Context;
import android.net.Uri;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Navidrome, or any server speaking the Subsonic API. Set up like Jellyfin, by pushing a file:
 * adb push navidrome.json /sdcard/Android/data/com.oso.xmbhome/files/navidrome.json
 * with {"url": "https://music.example.com", "user": "<user>", "password": "<password>"}.
 * Requests carry a salted token, never the password. Songs are scrobbled to Navidrome, which
 * passes them on to Last.fm (and ListenBrainz) when they're linked in its settings.
 */
final class NavidromeLibrary extends Library {
    private static final String TAG = "XmbNavidrome";
    private static final long ALBUMS_FRESH_MS = 3600_000;
    private static final int COVER = 272, PAGE = 500;

    /** All albums by name: Subsonic can't filter them by letter, so they're asked once an hour. */
    private static List<Entry> albums;
    private static long albumsAt;
    private static String albumsFor;

    private final String base, auth;

    private NavidromeLibrary(String base, String user, String password) {
        this.base = base;
        byte[] raw = new byte[8];
        new SecureRandom().nextBytes(raw);
        StringBuilder salt = new StringBuilder();
        for (byte b : raw) salt.append(String.format("%02x", b));
        auth = "u=" + Uri.encode(user) + "&t=" + md5(password + salt) + "&s=" + salt + "&v=1.16.1&c=xmb-androidtv&f=json";
    }

    static NavidromeLibrary load(Context c) {
        File f = new File(c.getExternalFilesDir(null), "navidrome.json");
        if (!f.exists()) return null;
        try (InputStream in = new FileInputStream(f)) {
            JSONObject o = new JSONObject(new String(Jellyfin.read(in), StandardCharsets.UTF_8));
            if (!o.has("url") || !o.has("user") || !o.has("password")) return null;
            return new NavidromeLibrary(o.getString("url").replaceAll("/+$", ""), o.getString("user"), o.getString("password"));
        } catch (IOException | JSONException e) {
            Log.w(TAG, "Bad navidrome.json", e);
            return null;
        }
    }

    /**
     * Checks a server, user name and password (with a token, as every request does) and keeps
     * them on the TV. Returns null on success, or what went wrong. Blocks.
     */
    static String signIn(Context c, String url, String user, String password) {
        String base = url.trim().replaceAll("/+$", "");
        if (!base.startsWith("http")) base = "https://" + base;
        NavidromeLibrary lib = new NavidromeLibrary(base, user, password);
        byte[] body = Jellyfin.fetch(base + "/rest/ping.view?" + lib.auth, null);
        if (body == null) return "Can't reach " + base;
        try {
            JSONObject r = new JSONObject(new String(body, StandardCharsets.UTF_8)).getJSONObject("subsonic-response");
            if (!"ok".equals(r.optString("status"))) {
                JSONObject err = r.optJSONObject("error");
                return err != null && err.optInt("code") == 40 ? "Wrong user name or password"
                        : err != null ? err.optString("message") : "The server refused";
            }
            JSONObject saved = new JSONObject().put("url", base).put("user", user).put("password", password);
            Jellyfin.write(new File(c.getExternalFilesDir(null), "navidrome.json"), saved.toString());
            albums = null;   // another server, maybe: ask again
            return null;
        } catch (JSONException e) {
            return "That doesn't look like a Navidrome or Subsonic server";
        } catch (IOException e) {
            return "Couldn't save the sign-in";
        }
    }

    @Override String name() { return "Navidrome"; }

    @Override
    List<Entry> children(Entry f) {
        try {
            switch (f.kind) {
                case ARTIST_LETTERS: return letters(Kind.ARTISTS);
                case ALBUM_LETTERS: return letters(Kind.ALBUMS);
                case ARTISTS: return artistsUnder(f.id);
                case ARTIST: {
                    JSONObject r = call("getArtist", "&id=" + f.id);
                    if (r == null) return null;
                    JSONArray list = r.getJSONObject("artist").optJSONArray("album");
                    List<Entry> out = albumEntries(list, true);
                    out.sort((a, b) -> b.sub == null || a.sub == null ? 0 : b.sub.compareTo(a.sub));   // newest first
                    return out;
                }
                case ALBUMS: return albumsUnder(f.id);
                case RECENT: return albumList("recent");
                case NEWEST: return albumList("newest");
                case PLAYLISTS: {
                    JSONObject r = call("getPlaylists", "");
                    if (r == null) return null;
                    JSONObject pl = r.optJSONObject("playlists");
                    JSONArray list = pl == null ? null : pl.optJSONArray("playlist");
                    List<Entry> out = new ArrayList<>();
                    for (int i = 0; list != null && i < list.length(); i++) {
                        JSONObject p = list.getJSONObject(i);
                        Entry e = new Entry(Kind.PLAYLIST, p.getString("id"), p.optString("name"));
                        e.sub = p.optInt("songCount") + " songs";
                        e.image = coverUrl(p.optString("coverArt", null));
                        out.add(e);
                    }
                    return out;
                }
                case ALBUM:
                case PLAYLIST: {
                    List<Track> tracks = tracks(f);
                    if (tracks == null) return null;
                    List<Entry> songs = new ArrayList<>();
                    for (Track t : tracks) songs.add(song(t, f.kind == Kind.PLAYLIST));
                    return withPlayAll(f, songs);
                }
                default: return new ArrayList<>();
            }
        } catch (JSONException e) {
            Log.w(TAG, "children", e);
            return null;
        }
    }

    private List<Entry> artistsUnder(String letter) throws JSONException {
        JSONObject r = call("getArtists", "");
        if (r == null) return null;
        JSONArray index = r.getJSONObject("artists").optJSONArray("index");
        List<Entry> out = new ArrayList<>();
        for (int i = 0; index != null && i < index.length(); i++) {
            JSONArray list = index.getJSONObject(i).optJSONArray("artist");
            for (int j = 0; list != null && j < list.length(); j++) {
                JSONObject a = list.getJSONObject(j);
                if (!letterOf(a.optString("name")).equals(letter)) continue;
                Entry e = new Entry(Kind.ARTIST, a.getString("id"), a.optString("name"));
                int n = a.optInt("albumCount");
                e.sub = n == 1 ? "1 album" : n + " albums";
                e.image = coverUrl(a.optString("coverArt", null));
                out.add(e);
            }
        }
        return out;
    }

    private List<Entry> albumsUnder(String letter) throws JSONException {
        if (albums == null || !base.equals(albumsFor) || SystemClock.elapsedRealtime() - albumsAt > ALBUMS_FRESH_MS) {
            List<Entry> all = new ArrayList<>();
            for (int offset = 0; ; offset += PAGE) {
                JSONObject r = call("getAlbumList2", "&type=alphabeticalByName&size=" + PAGE + "&offset=" + offset);
                if (r == null) return null;
                JSONArray list = r.getJSONObject("albumList2").optJSONArray("album");
                all.addAll(albumEntries(list, false));
                if (list == null || list.length() < PAGE) break;
            }
            albums = all;
            albumsAt = SystemClock.elapsedRealtime();
            albumsFor = base;
        }
        List<Entry> out = new ArrayList<>();
        for (Entry e : albums) if (letterOf(e.title).equals(letter)) out.add(e);
        return out;
    }

    private List<Entry> albumList(String type) throws JSONException {
        JSONObject r = call("getAlbumList2", "&type=" + type + "&size=100");
        if (r == null) return null;
        return albumEntries(r.getJSONObject("albumList2").optJSONArray("album"), false);
    }

    private List<Entry> albumEntries(JSONArray list, boolean byYear) throws JSONException {
        List<Entry> out = new ArrayList<>();
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject a = list.getJSONObject(i);
            Entry e = new Entry(Kind.ALBUM, a.getString("id"), a.optString("name"));
            e.sub = byYear ? (a.optInt("year") > 0 ? String.valueOf(a.optInt("year")) : null) : a.optString("artist", null);
            e.image = coverUrl(a.optString("coverArt", null));
            out.add(e);
        }
        return out;
    }

    @Override
    List<Entry> search(String q) {
        try {
            JSONObject r = call("search3", "&query=" + Uri.encode(q) + "&artistCount=50&albumCount=50&songCount=100");
            if (r == null) return null;
            JSONObject res = r.optJSONObject("searchResult3");
            List<Entry> artists = new ArrayList<>(), albumList = new ArrayList<>(), songs = new ArrayList<>();
            JSONArray a = res == null ? null : res.optJSONArray("artist");
            for (int i = 0; a != null && i < a.length(); i++) {
                JSONObject it = a.getJSONObject(i);
                Entry e = new Entry(Kind.ARTIST, it.getString("id"), it.optString("name"));
                e.image = coverUrl(it.optString("coverArt", null));
                artists.add(e);
            }
            albumList.addAll(albumEntries(res == null ? null : res.optJSONArray("album"), false));
            for (Track t : parseSongs(res == null ? null : res.optJSONArray("song"))) songs.add(song(t, true));
            return searchFolders(artists, albumList, songs);
        } catch (JSONException e) {
            Log.w(TAG, "search", e);
            return null;
        }
    }

    @Override
    List<Track> tracks(Entry what) {
        try {
            switch (what.kind) {
                case SHUFFLE_LIBRARY: {
                    JSONObject r = call("getRandomSongs", "&size=" + SHUFFLE_SIZE);
                    return r == null ? null : parseSongs(r.getJSONObject("randomSongs").optJSONArray("song"));
                }
                case PLAYLIST: {
                    JSONObject r = call("getPlaylist", "&id=" + what.id);
                    return r == null ? null : parseSongs(r.getJSONObject("playlist").optJSONArray("entry"));
                }
                case ARTIST: {
                    JSONObject r = call("getArtist", "&id=" + what.id);
                    if (r == null) return null;
                    JSONArray list = r.getJSONObject("artist").optJSONArray("album");
                    List<Track> out = new ArrayList<>();
                    for (int i = 0; list != null && i < list.length(); i++) {
                        JSONObject al = call("getAlbum", "&id=" + list.getJSONObject(i).getString("id"));
                        if (al != null) out.addAll(parseSongs(al.getJSONObject("album").optJSONArray("song")));
                    }
                    return out;
                }
                default: {
                    JSONObject r = call("getAlbum", "&id=" + what.id);
                    return r == null ? null : parseSongs(r.getJSONObject("album").optJSONArray("song"));
                }
            }
        } catch (JSONException e) {
            Log.w(TAG, "tracks", e);
            return null;
        }
    }

    private List<Track> parseSongs(JSONArray list) throws JSONException {
        List<Track> out = new ArrayList<>();
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject s = list.getJSONObject(i);
            if (s.optBoolean("isDir") || s.optBoolean("isVideo")) continue;
            Track t = new Track();
            t.id = s.getString("id");
            t.title = s.optString("title");
            t.artist = s.optString("artist");
            t.album = s.optString("album");
            t.albumId = s.optString("albumId", null);
            t.durationMs = s.optLong("duration") * 1000;
            String art = s.optString("coverArt", null);
            if (art != null) t.image = base + "/rest/getCoverArt.view?id=" + Uri.encode(art) + "&size=512&" + auth;
            out.add(t);
        }
        return out;
    }

    private String coverUrl(String coverArt) {
        if (coverArt == null || coverArt.isEmpty()) return null;
        return base + "/rest/getCoverArt.view?id=" + Uri.encode(coverArt) + "&size=" + COVER + "&" + auth;
    }

    @Override
    Uri stream(Track t) {
        return Uri.parse(base + "/rest/stream.view?id=" + Uri.encode(t.id) + "&" + auth);
    }

    /** Downloads, unlike streams, don't show on Navidrome as Now Playing: songs fetched ahead stay quiet. */
    @Override
    Uri download(Track t) {
        return Uri.parse(base + "/rest/download.view?id=" + Uri.encode(t.id) + "&" + auth);
    }

    @Override
    Map<String, String> streamHeaders() {
        Map<String, String> h = new HashMap<>();
        h.put("User-Agent", Jellyfin.USER_AGENT);
        return h;
    }

    @Override
    void nowPlaying(Track t) {
        call("scrobble", "&id=" + Uri.encode(t.id) + "&submission=false");
    }

    @Override
    void played(Track t, long startedAtMillis) {
        call("scrobble", "&id=" + Uri.encode(t.id) + "&time=" + startedAtMillis + "&submission=true");
    }

    // ---------------------------------------------------------------- http

    /** The "subsonic-response" of a call, or null if the server can't be reached or says it failed. */
    private JSONObject call(String method, String params) {
        byte[] body = Jellyfin.fetch(base + "/rest/" + method + ".view?" + auth + params, null);
        if (body == null) return null;
        try {
            JSONObject r = new JSONObject(new String(body, StandardCharsets.UTF_8)).getJSONObject("subsonic-response");
            if (!"ok".equals(r.optString("status"))) {
                JSONObject err = r.optJSONObject("error");
                Log.w(TAG, method + ": " + (err == null ? r : err.optString("message")));
                return null;
            }
            return r;
        } catch (JSONException e) {
            Log.w(TAG, method, e);
            return null;
        }
    }

    private static String md5(String s) {
        try {
            byte[] d = MessageDigest.getInstance("MD5").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (byte b : d) out.append(String.format("%02x", b));
            return out.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
