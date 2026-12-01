package com.oso.xmbhome;

import android.content.Context;
import android.net.Uri;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Jellyfin's music library, as the same user as the Watch column. */
final class JellyfinLibrary extends Library {
    private static final String TAG = "XmbJellyfinMusic";
    private static final long ARTISTS_FRESH_MS = 3600_000;
    private static final int PAGE = 200, COVER = 136;
    private static final long TICKS_PER_MS = 10_000;

    /** Album artists, all of them: the server can't filter them by letter, so they're asked once an hour. */
    private static List<Entry> artists;
    private static long artistsAt;

    private final Jellyfin jf;
    private final Context context;

    private JellyfinLibrary(Jellyfin jf, Context c) {
        this.jf = jf;
        context = c.getApplicationContext();
    }

    static JellyfinLibrary load(Context c) {
        Jellyfin jf = Jellyfin.load(c);
        return jf == null ? null : new JellyfinLibrary(jf, c);
    }

    @Override String name() { return "Jellyfin"; }

    @Override
    List<Entry> children(Entry f) {
        try {
            String user = jf.userId();
            if (user == null) return null;
            switch (f.kind) {
                case ARTIST_LETTERS: return letters(Kind.ARTISTS);
                case ALBUM_LETTERS: return letters(Kind.ALBUMS);
                case ARTISTS: return artistsUnder(user, f.id);
                case ARTIST: return albums(user, "&albumArtistIds=" + f.id + "&sortBy=ProductionYear,SortName&sortOrder=Descending", true);
                case ALBUMS: return albums(user, (f.id.equals("#") ? "&nameLessThan=A" : "&nameStartsWith=" + f.id) + "&sortBy=SortName", false);
                case RECENT: return albums(user, "&sortBy=DatePlayed&sortOrder=Descending&filters=IsPlayed&limit=" + PAGE, false);
                case NEWEST: return albums(user, "&sortBy=DateCreated&sortOrder=Descending&limit=" + PAGE, false);
                case PLAYLISTS: return playlists(user);
                case ALBUM:
                case PLAYLIST: {
                    List<Entry> songs = new ArrayList<>();
                    List<Track> tracks = tracks(f);
                    if (tracks == null) return null;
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

    private List<Entry> artistsUnder(String user, String letter) throws JSONException {
        if (artists == null || SystemClock.elapsedRealtime() - artistsAt > ARTISTS_FRESH_MS) {
            String body = jf.get("/Artists/AlbumArtists?userId=" + user + "&enableImages=true&imageTypeLimit=1&fields=SortName");
            if (body == null) return null;
            JSONArray items = new JSONObject(body).optJSONArray("Items");
            List<Entry> all = new ArrayList<>();
            for (int i = 0; items != null && i < items.length(); i++) {
                JSONObject it = items.getJSONObject(i);
                Entry e = new Entry(Kind.ARTIST, it.getString("Id"), it.optString("Name"));
                e.image = cover(it, it.getString("Id"));
                all.add(e);
            }
            artists = all;
            artistsAt = SystemClock.elapsedRealtime();
        }
        List<Entry> out = new ArrayList<>();
        for (Entry e : artists) if (letterOf(e.title).equals(letter)) out.add(e);
        return out;
    }

    private List<Entry> albums(String user, String query, boolean byYear) throws JSONException {
        String body = jf.get("/Items?userId=" + user + "&includeItemTypes=MusicAlbum&recursive=true&enableImageTypes=Primary"
                + "&fields=ChildCount" + query);
        if (body == null) return null;
        JSONArray items = new JSONObject(body).optJSONArray("Items");
        List<Entry> out = new ArrayList<>();
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject it = items.getJSONObject(i);
            Entry e = new Entry(Kind.ALBUM, it.getString("Id"), it.optString("Name"));
            String artist = it.optString("AlbumArtist", "");
            int year = it.optInt("ProductionYear");
            e.sub = byYear ? (year > 0 ? String.valueOf(year) : null) : artist.isEmpty() ? null : artist;
            e.image = cover(it, it.getString("Id"));
            out.add(e);
        }
        return out;
    }

    private List<Entry> playlists(String user) throws JSONException {
        String body = jf.get("/Items?userId=" + user + "&includeItemTypes=Playlist&recursive=true&mediaTypes=Audio&fields=ChildCount");
        if (body == null) return null;
        JSONArray items = new JSONObject(body).optJSONArray("Items");
        List<Entry> out = new ArrayList<>();
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject it = items.getJSONObject(i);
            Entry e = new Entry(Kind.PLAYLIST, it.getString("Id"), it.optString("Name"));
            if (it.has("ChildCount")) e.sub = it.optInt("ChildCount") + " songs";
            e.image = cover(it, it.getString("Id"));
            out.add(e);
        }
        return out;
    }

    @Override
    List<Entry> search(String q) {
        try {
            String user = jf.userId();
            if (user == null) return null;
            String term = Uri.encode(q);
            String a = jf.get("/Artists/AlbumArtists?userId=" + user + "&searchTerm=" + term + "&limit=50&enableImages=true&imageTypeLimit=1");
            String al = jf.get("/Items?userId=" + user + "&includeItemTypes=MusicAlbum&recursive=true&searchTerm=" + term + "&limit=50");
            String s = jf.get("/Items?userId=" + user + "&includeItemTypes=Audio&recursive=true&searchTerm=" + term + "&limit=100");
            if (a == null && al == null && s == null) return null;
            List<Entry> artistList = new ArrayList<>(), albumList = new ArrayList<>(), songList = new ArrayList<>();
            JSONArray items = a == null ? null : new JSONObject(a).optJSONArray("Items");
            for (int i = 0; items != null && i < items.length(); i++) {
                JSONObject it = items.getJSONObject(i);
                Entry e = new Entry(Kind.ARTIST, it.getString("Id"), it.optString("Name"));
                e.image = cover(it, it.getString("Id"));
                artistList.add(e);
            }
            items = al == null ? null : new JSONObject(al).optJSONArray("Items");
            for (int i = 0; items != null && i < items.length(); i++) {
                JSONObject it = items.getJSONObject(i);
                Entry e = new Entry(Kind.ALBUM, it.getString("Id"), it.optString("Name"));
                e.sub = it.optString("AlbumArtist", null);
                e.image = cover(it, it.getString("Id"));
                albumList.add(e);
            }
            if (s != null) for (Track t : parseTracks(new JSONObject(s).optJSONArray("Items"))) songList.add(song(t, true));
            return searchFolders(artistList, albumList, songList);
        } catch (JSONException e) {
            Log.w(TAG, "search", e);
            return null;
        }
    }

    @Override
    List<Track> tracks(Entry what) {
        try {
            String user = jf.userId();
            if (user == null) return null;
            String q = "&fields=AlbumId,RunTimeTicks";
            String body;
            switch (what.kind) {
                case SHUFFLE_LIBRARY:
                    body = jf.get("/Items?userId=" + user + "&includeItemTypes=Audio&recursive=true&sortBy=Random&limit=" + SHUFFLE_SIZE + q);
                    break;
                case PLAYLIST:
                    body = jf.get("/Playlists/" + what.id + "/Items?userId=" + user + q);
                    break;
                case ARTIST:
                    body = jf.get("/Items?userId=" + user + "&artistIds=" + what.id + "&includeItemTypes=Audio&recursive=true"
                            + "&sortBy=Album,ParentIndexNumber,IndexNumber" + q);
                    break;
                default:
                    body = jf.get("/Items?userId=" + user + "&parentId=" + what.id + "&includeItemTypes=Audio&recursive=true"
                            + "&sortBy=ParentIndexNumber,IndexNumber,SortName" + q);
                    break;
            }
            if (body == null) return null;
            List<Track> out = parseTracks(new JSONObject(body).optJSONArray("Items"));
            if (what.kind == Kind.SHUFFLE_LIBRARY) Collections.shuffle(out);
            return out;
        } catch (JSONException e) {
            Log.w(TAG, "tracks", e);
            return null;
        }
    }

    private List<Track> parseTracks(JSONArray items) throws JSONException {
        List<Track> out = new ArrayList<>();
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject it = items.getJSONObject(i);
            if (!it.optString("Type").equals("Audio")) continue;
            Track t = new Track();
            t.id = it.getString("Id");
            t.title = it.optString("Name");
            t.album = it.optString("Album");
            t.albumId = it.optString("AlbumId", null);
            JSONArray artists = it.optJSONArray("Artists");
            t.artist = artists != null && artists.length() > 0 ? artists.optString(0) : it.optString("AlbumArtist");
            t.durationMs = it.optLong("RunTimeTicks") / TICKS_PER_MS;
            if (t.albumId != null && it.has("AlbumPrimaryImageTag")) {
                t.image = jf.url("/Items/" + t.albumId + "/Images/Primary?fillWidth=512&fillHeight=512&quality=85");
            }
            out.add(t);
        }
        return out;
    }

    private String cover(JSONObject it, String id) {
        JSONObject tags = it.optJSONObject("ImageTags");
        if (tags == null || !tags.has("Primary")) return null;
        return jf.url("/Items/" + id + "/Images/Primary?fillWidth=" + COVER * 2 + "&fillHeight=" + COVER * 2 + "&quality=85");
    }

    /** Jellyfin sends the file as it is when Android can play it, else an MP3 of it. It needs the user. */
    @Override
    Uri stream(Track t) {
        String user = Jellyfin.currentUserId(context);
        return Uri.parse(jf.url("/Audio/" + t.id + "/universal?deviceId=xmb-androidtv&userId=" + (user == null ? "" : user)
                + "&container=mp3,aac,m4a,m4b,flac,ogg,oga,opus,wav,webma"
                + "&transcodingContainer=mp3&transcodingProtocol=http&audioCodec=mp3&maxStreamingBitrate=320000"));
    }

    @Override Map<String, String> streamHeaders() { return jf.headers(); }

    @Override void nowPlaying(Track t) { }

    @Override
    void played(Track t, long startedAtMillis) {
        try {
            jf.setPlayed(t.id, true);
        } catch (JSONException ignored) {
        }
    }
}
