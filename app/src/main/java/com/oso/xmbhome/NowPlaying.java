package com.oso.xmbhome;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.MediaMetadata;
import android.media.browse.MediaBrowser;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * What is playing. With notification access (granted once over ADB, see MediaListener) every
 * app's media session is visible: title, artist, artwork and play/pause, for XMB's own music,
 * Jellyfin, Spotify, AirPlay alike. Without it, the original guess: Spotify's session (through
 * its media library service) or its broadcasts give the song; for anything else Android only says
 * that audio is playing, so the source is guessed as the last app this launcher opened.
 * Listened to only while the launcher is started.
 */
final class NowPlaying {
    static final String SPOTIFY = "com.spotify.tv.android";
    private static final String TAG = "XmbNowPlaying";
    private static final String SPOTIFY_SERVICE = "com.spotify.androidtv.medialibraryservice.AndroidTvMediaLibraryService";

    /** Something playing, or paused but still able to resume. */
    static final class Info {
        String pkg, title, artist, text;
        Bitmap art;
        boolean playing;
        MediaController controller;   // null when only guessed: no controls

        boolean sameAs(Info o) {
            return o != null && TextUtils.equals(pkg, o.pkg) && TextUtils.equals(title, o.title)
                    && TextUtils.equals(artist, o.artist) && playing == o.playing && art == o.art
                    && (controller == null) == (o.controller == null);
        }
    }

    interface Listener { void onNowPlaying(Info info); }

    private final Context context;
    private final Listener listener;
    private final AudioManager audio;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ComponentName listenerComponent;
    private MediaSessionManager sessions;
    private final List<MediaController> controllers = new ArrayList<>();
    private Info last;
    private String track, artist;
    private boolean spotifyPlaying, registered, spotifyRefused, useSessions;
    private final boolean spotifyInstalled;
    private MediaBrowser browser;
    private MediaController spotifyController;

    private final BroadcastReceiver spotify = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (i.getAction() == null) return;
            if (i.getAction().endsWith("metadatachanged")) {
                track = i.getStringExtra("track");
                artist = i.getStringExtra("artist");
            } else if (i.getAction().endsWith("playbackstatechanged")) {
                spotifyPlaying = i.getBooleanExtra("playing", false);
            }
            publish();
        }
    };

    private final AudioManager.AudioPlaybackCallback playback = new AudioManager.AudioPlaybackCallback() {
        @Override
        public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) {
            publish();
        }
    };

    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsChanged = this::watch;

    private final MediaController.Callback sessionCallback = new MediaController.Callback() {
        @Override public void onMetadataChanged(MediaMetadata m) { publish(); }
        @Override public void onPlaybackStateChanged(PlaybackState s) { publish(); }
        @Override public void onSessionDestroyed() { publish(); }
    };

    NowPlaying(Context c, Listener l) {
        context = c;
        listener = l;
        audio = c.getSystemService(AudioManager.class);
        prefs = c.getSharedPreferences("xmb", Context.MODE_PRIVATE);
        listenerComponent = new ComponentName(c, MediaListener.class);
        boolean installed;
        try {
            c.getPackageManager().getPackageInfo(SPOTIFY, 0);
            installed = true;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            installed = false;
        }
        spotifyInstalled = installed;
    }

    /** Remember the last app opened from the launcher: the best guess for "Now Playing...". */
    void launched(String pkg) {
        if (pkg != null) prefs.edit().putString("last_app", pkg).apply();
    }

    boolean hasSessionAccess() {
        String enabled = Settings.Secure.getString(context.getContentResolver(), "enabled_notification_listeners");
        return enabled != null && enabled.contains(listenerComponent.flattenToString());
    }

    void start() {
        if (registered) return;
        registered = true;
        spotifyRefused = false;
        useSessions = false;
        if (hasSessionAccess()) {
            try {
                sessions = context.getSystemService(MediaSessionManager.class);
                sessions.addOnActiveSessionsChangedListener(sessionsChanged, listenerComponent, main);
                watch(sessions.getActiveSessions(listenerComponent));
                useSessions = true;
            } catch (SecurityException e) {
                Log.w(TAG, "notification access listed but refused", e);
            }
        }
        if (!useSessions) {
            IntentFilter f = new IntentFilter();
            f.addAction("com.spotify.music.metadatachanged");
            f.addAction("com.spotify.music.playbackstatechanged");
            context.registerReceiver(spotify, f, Context.RECEIVER_EXPORTED);
            audio.registerAudioPlaybackCallback(playback, main);
        }
        publish();
    }

    void stop() {
        if (!registered) return;
        registered = false;
        if (useSessions) {
            sessions.removeOnActiveSessionsChangedListener(sessionsChanged);
            watch(null);
        } else {
            context.unregisterReceiver(spotify);
            audio.unregisterAudioPlaybackCallback(playback);
            disconnectSpotify();
        }
    }

    private void watch(List<MediaController> active) {
        for (MediaController c : controllers) c.unregisterCallback(sessionCallback);
        controllers.clear();
        if (active != null) {
            for (MediaController c : active) {
                c.registerCallback(sessionCallback, main);
                controllers.add(c);
            }
        }
        if (registered) publish();
    }

    private void publish() {
        Info info = useSessions ? fromSessions() : guess();
        if (info == null ? last == null : info.sameAs(last)) return;
        last = info;
        listener.onNowPlaying(info);
    }

    /** The playing session; else a paused one that can carry on (XMB's own music, say). */
    private Info fromSessions() {
        MediaController best = null;
        for (MediaController c : controllers) {
            PlaybackState s = c.getPlaybackState();
            int st = s == null ? PlaybackState.STATE_NONE : s.getState();
            boolean playing = st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING;
            boolean paused = st == PlaybackState.STATE_PAUSED && c.getMetadata() != null;
            if (playing) { best = c; break; }
            if (paused && best == null) best = c;
        }
        if (best == null) return null;
        MediaMetadata m = best.getMetadata();
        PlaybackState s = best.getPlaybackState();
        Info i = new Info();
        i.pkg = best.getPackageName();
        i.controller = best;
        i.playing = s != null && (s.getState() == PlaybackState.STATE_PLAYING || s.getState() == PlaybackState.STATE_BUFFERING);
        if (m != null) {
            i.title = m.getString(MediaMetadata.METADATA_KEY_TITLE);
            i.artist = m.getString(MediaMetadata.METADATA_KEY_ARTIST);
            if (TextUtils.isEmpty(i.artist)) i.artist = m.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
            i.art = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (i.art == null) i.art = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (i.art == null) i.art = m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        }
        if (TextUtils.isEmpty(i.title)) i.text = "Now Playing...";
        else i.text = TextUtils.isEmpty(i.artist) ? i.title : i.title + " — " + i.artist;
        return i;
    }

    // ---------------------------------------------------------------- without notification access

    private Info guess() {
        boolean playing = audio.isMusicActive();
        if (playing && registered && spotifyInstalled) connectSpotify();
        if (!playing) return null;
        Info i = new Info();
        i.playing = true;
        if (spotifyPlaying && !TextUtils.isEmpty(track)) {
            i.pkg = SPOTIFY;
            i.title = track;
            i.artist = artist;
            i.text = TextUtils.isEmpty(artist) ? track : track + " — " + artist;
        } else {
            i.pkg = prefs.getString("last_app", null);
            i.text = "Now Playing...";
        }
        return i;
    }

    /**
     * Spotify's TV app sends no broadcasts, but it exposes a media library service; connecting to
     * it as a browser hands us its session, whose metadata has the song and artist. Connected only
     * while audio plays and the launcher is started, so it never wakes Spotify by itself.
     */
    private void connectSpotify() {
        if (browser != null || spotifyRefused) return;
        browser = new MediaBrowser(context, new ComponentName(SPOTIFY, SPOTIFY_SERVICE), new MediaBrowser.ConnectionCallback() {
            @Override
            public void onConnected() {
                if (browser == null) return;
                spotifyController = new MediaController(context, browser.getSessionToken());
                spotifyController.registerCallback(spotifySession, main);
                readSpotify();
            }

            @Override
            public void onConnectionFailed() {
                spotifyRefused = true;   // don't keep knocking until the next start
                disconnectSpotify();
            }

            @Override
            public void onConnectionSuspended() {
                disconnectSpotify();
            }
        }, null);
        try {
            browser.connect();
        } catch (IllegalStateException | SecurityException e) {
            spotifyRefused = true;
            browser = null;
        }
    }

    private void disconnectSpotify() {
        if (spotifyController != null) spotifyController.unregisterCallback(spotifySession);
        spotifyController = null;
        if (browser != null) {
            try { browser.disconnect(); } catch (IllegalStateException ignored) { }
        }
        browser = null;
    }

    private final MediaController.Callback spotifySession = new MediaController.Callback() {
        @Override public void onMetadataChanged(MediaMetadata m) { readSpotify(); }
        @Override public void onPlaybackStateChanged(PlaybackState s) { readSpotify(); }
        @Override public void onSessionDestroyed() { disconnectSpotify(); publish(); }
    };

    private void readSpotify() {
        if (spotifyController == null) return;
        MediaMetadata m = spotifyController.getMetadata();
        PlaybackState st = spotifyController.getPlaybackState();
        if (m != null) {
            track = m.getString(MediaMetadata.METADATA_KEY_TITLE);
            artist = m.getString(MediaMetadata.METADATA_KEY_ARTIST);
        }
        spotifyPlaying = st != null && st.getState() == PlaybackState.STATE_PLAYING;
        publish();
    }
}
