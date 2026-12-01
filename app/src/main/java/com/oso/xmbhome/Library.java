package com.oso.xmbhome;

import android.content.Context;
import android.net.Uri;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A music library XMB can browse and play from: Jellyfin or Navidrome (any Subsonic server),
 * picked in XMB Settings. Everything here blocks on the network: never call it on the main thread.
 */
abstract class Library {
    /** What a row in the Music column is: a folder to open, a song, or something to do. */
    enum Kind {
        ARTIST_LETTERS, ARTISTS, ARTIST, ALBUM_LETTERS, ALBUMS, ALBUM, PLAYLISTS, PLAYLIST,
        RECENT, NEWEST, SEARCH_ARTISTS, SEARCH_ALBUMS, SEARCH_SONGS,
        SONG, PLAY_ALL, SHUFFLE, SHUFFLE_LIBRARY, SEARCH;

        boolean isFolder() {
            return this != SONG && this != PLAY_ALL && this != SHUFFLE && this != SHUFFLE_LIBRARY && this != SEARCH;
        }
    }

    static final class Entry {
        final Kind kind;
        final String id;      // artist, album or playlist id; a letter; a search query
        String title, sub, image;
        Track track;          // songs
        Entry target;         // Play All and Shuffle: what they play
        List<Entry> contents; // a folder whose contents are already known (search results)

        Entry(Kind kind, String id, String title) {
            this.kind = kind;
            this.id = id;
            this.title = title;
        }
    }

    static final class Track {
        String id, title, artist, album, albumId, image;
        long durationMs;
    }

    static final String LETTERS = "#ABCDEFGHIJKLMNOPQRSTUVWXYZ";
    static final int SHUFFLE_SIZE = 300;

    /** The library picked in XMB Settings, else whichever is set up; null if neither is. */
    static Library current(Context c) {
        String pick = new Prefs(c).musicLibrary();
        Library jf = JellyfinLibrary.load(c), nd = NavidromeLibrary.load(c);
        if ("navidrome".equals(pick) && nd != null) return nd;
        if ("jellyfin".equals(pick) && jf != null) return jf;
        return jf != null ? jf : nd;
    }

    abstract String name();

    /** Contents of a folder. */
    abstract List<Entry> children(Entry folder);

    /** Artists, albums and songs matching a query, as up to three folders. */
    abstract List<Entry> search(String query);

    /** What Play All or Shuffle plays: an album, playlist, artist, or the whole library. */
    abstract List<Track> tracks(Entry what);

    abstract Uri stream(Track t);

    abstract Map<String, String> streamHeaders();

    /** Where to download a song to keep it, for playing later; the stream unless the server has better. */
    Uri download(Track t) { return stream(t); }

    /** A song started: Navidrome passes it on to Last.fm as Now Playing. */
    abstract void nowPlaying(Track t);

    /** A song was listened to (half of it, or four minutes): played on Jellyfin, scrobbled on Navidrome. */
    abstract void played(Track t, long startedAtMillis);

    // ---------------------------------------------------------------- shared shapes

    /** The Music column's own folders, the same for every library. */
    static List<Entry> roots() {
        List<Entry> e = new ArrayList<>();
        e.add(note(new Entry(Kind.SEARCH, "", "Search"), "Artists, albums and songs"));
        e.add(note(new Entry(Kind.SHUFFLE_LIBRARY, "", "Shuffle All"), "Your whole music library"));
        e.add(new Entry(Kind.ARTIST_LETTERS, "", "Artists"));
        e.add(new Entry(Kind.ALBUM_LETTERS, "", "Albums"));
        e.add(new Entry(Kind.PLAYLISTS, "", "Playlists"));
        e.add(new Entry(Kind.RECENT, "", "Recently Played"));
        e.add(new Entry(Kind.NEWEST, "", "Recently Added"));
        return e;
    }

    static List<Entry> letters(Kind kind) {
        List<Entry> e = new ArrayList<>();
        for (char ch : LETTERS.toCharArray()) e.add(new Entry(kind, String.valueOf(ch), String.valueOf(ch)));
        return e;
    }

    /** The letter an artist or album files under: A to Z, everything else under #. */
    static String letterOf(String name) {
        String n = name == null ? "" : name.trim();
        if (n.regionMatches(true, 0, "The ", 0, 4)) n = n.substring(4);
        if (n.isEmpty()) return "#";
        char ch = Character.toUpperCase(n.charAt(0));
        return ch >= 'A' && ch <= 'Z' ? String.valueOf(ch) : "#";
    }

    /** Search results: a folder each for the artists, albums and songs found, leaving out empty ones. */
    static List<Entry> searchFolders(List<Entry> artists, List<Entry> albums, List<Entry> songs) {
        List<Entry> out = new ArrayList<>();
        Object[][] groups = {{Kind.SEARCH_ARTISTS, "Artists", artists}, {Kind.SEARCH_ALBUMS, "Albums", albums},
                {Kind.SEARCH_SONGS, "Songs", songs}};
        for (Object[] g : groups) {
            @SuppressWarnings("unchecked") List<Entry> list = (List<Entry>) g[2];
            if (list.isEmpty()) continue;
            Entry f = note(new Entry((Kind) g[0], "", (String) g[1]), String.valueOf(list.size()));
            f.contents = list;
            out.add(f);
        }
        return out;
    }

    /** An album's or playlist's songs come after Play All and Shuffle. */
    static List<Entry> withPlayAll(Entry folder, List<Entry> songs) {
        List<Entry> e = new ArrayList<>();
        if (songs.isEmpty()) return e;
        Entry all = note(new Entry(Kind.PLAY_ALL, folder.id, "Play All"), songs.size() + (songs.size() == 1 ? " song" : " songs"));
        all.target = folder;
        Entry shuffle = new Entry(Kind.SHUFFLE, folder.id, "Shuffle");
        shuffle.target = folder;
        e.add(all);
        e.add(shuffle);
        e.addAll(songs);
        return e;
    }

    static Entry song(Track t, boolean showAlbum) {
        Entry e = new Entry(Kind.SONG, t.id, t.title);
        e.track = t;
        String time = t.durationMs > 0 ? duration(t.durationMs) : null;
        String who = showAlbum && t.album != null && !t.album.isEmpty() ? t.artist + " · " + t.album : t.artist;
        e.sub = time == null ? who : who == null || who.isEmpty() ? time : time + " · " + who;
        return e;
    }

    static String duration(long ms) {
        long s = ms / 1000;
        return s / 60 + ":" + String.format(java.util.Locale.ROOT, "%02d", s % 60);
    }

    static Entry note(Entry e, String sub) {
        e.sub = sub;
        return e;
    }
}
