package com.oso.xmbhome;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Music played by XMB itself, as on the PS3: songs streamed from the music library (Jellyfin or
 * Navidrome) in the background while Home or any app is in front. A media session makes it answer
 * the remote's media keys and show in Now Playing. A song listened to for half its length (or four
 * minutes) counts as played: marked on Jellyfin, scrobbled to Navidrome and on to Last.fm.
 * While a song plays, the screen stays on: the TV neither dims to its screensaver nor sleeps.
 */
public class MusicService extends Service {
    private static final String TAG = "XmbMusic";
    private static final String CHANNEL = "music";
    private static final int NOTIFICATION = 1;
    private static final String ACTION_START = "start", ACTION_COMMAND = "command";
    static final String CMD_TOGGLE = "toggle", CMD_NEXT = "next", CMD_PREVIOUS = "previous", CMD_STOP = "stop",
            CMD_SHUFFLE = "shuffle", CMD_REPEAT = "repeat", CMD_JUMP = "jump";
    static final int REPEAT_OFF = 0, REPEAT_ALL = 1, REPEAT_ONE = 2;
    private static final int MAX_SKIPS = 5;                // songs in a row that fail before giving up
    private static final long SCROBBLE_AFTER_MS = 240_000, SCROBBLE_MIN_MS = 30_000, TICK_MS = 1000;

    /** What the player screen and the Music column show. A copy: never changed once handed out. */
    static final class State {
        Library.Track track;
        Bitmap art;
        boolean playing, buffering, shuffle;
        int repeat, index, size;
    }

    interface Listener { void onMusicState(State s); }

    private static final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private static MusicService running;
    private static State state = new State();
    private static int audioSession;

    /** What to play next, handed from the launcher to the service. */
    private static Library.Entry pendingEntry;
    private static List<Library.Track> pendingTracks;
    private static int pendingStart;
    private static boolean pendingShuffle;

    private final ExecutorService worker = Executors.newSingleThreadExecutor(),
            downloads = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Library.Track> queue = new ArrayList<>(), original = new ArrayList<>();
    private int index = -1, skips, repeat = REPEAT_OFF;
    private boolean shuffle;
    private MediaPlayer player;
    private MediaSession session;
    private AudioManager audio;
    private AudioFocusRequest focus;
    private Library library;
    private boolean prepared, playWhenReady, pausedByFocus, scrobbled;
    private long startedAt, listenedMs, lastTick;
    private Bitmap art;
    private PowerManager.WakeLock screenOn;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            countListening();
            main.postDelayed(this, TICK_MS);
        }
    };

    // ---------------------------------------------------------------- entry points

    /** Plays an album, playlist or artist from its first song, or shuffled; or Shuffle All. */
    static void play(Context c, Library.Entry what, boolean shuffled) {
        pendingEntry = what;
        pendingTracks = null;
        pendingShuffle = shuffled;
        c.startForegroundService(new Intent(c, MusicService.class).setAction(ACTION_START));
    }

    /** Plays a list of songs (an album's, a search's) from the one picked. */
    static void play(Context c, List<Library.Track> tracks, int start) {
        pendingEntry = null;
        pendingTracks = new ArrayList<>(tracks);
        pendingStart = start;
        pendingShuffle = false;
        c.startForegroundService(new Intent(c, MusicService.class).setAction(ACTION_START));
    }

    static void command(Context c, String cmd) {
        if (running == null) return;
        c.startService(new Intent(c, MusicService.class).setAction(ACTION_COMMAND).putExtra("cmd", cmd));
    }

    /** Plays the song at this place in the queue (from Up Next). */
    static void jump(Context c, int index) {
        if (running == null) return;
        c.startService(new Intent(c, MusicService.class).setAction(ACTION_COMMAND).putExtra("cmd", CMD_JUMP)
                .putExtra("index", index));
    }

    /** The songs after the one playing, at most this many: Up Next. */
    static List<Library.Track> upNext(int max) {
        MusicService s = running;
        List<Library.Track> out = new ArrayList<>();
        if (s == null || s.index < 0) return out;
        for (int i = s.index + 1; i < s.queue.size() && out.size() < max; i++) out.add(s.queue.get(i));
        return out;
    }

    static State state() { return state; }

    static boolean active() { return running != null && state.track != null; }

    /** Where the song is, in ms; 0 when nothing plays. */
    static long position() {
        MusicService s = running;
        return s != null && s.prepared ? s.player.getCurrentPosition() : 0;
    }

    /** The audio session every song plays in, so the visualizer can listen to it; 0 if none yet. */
    static int audioSession() { return audioSession; }

    static void addListener(Listener l) { listeners.add(l); l.onMusicState(state); }

    static void removeListener(Listener l) { listeners.remove(l); }

    @Override
    public void onCreate() {
        super.onCreate();
        running = this;
        audio = getSystemService(AudioManager.class);
        // Deprecated for apps in front, but the one way to keep the screen on behind other apps.
        @SuppressWarnings("deprecation") int level = PowerManager.SCREEN_BRIGHT_WAKE_LOCK;
        screenOn = getSystemService(PowerManager.class).newWakeLock(level | PowerManager.ON_AFTER_RELEASE, "xmb:music");
        screenOn.setReferenceCounted(false);
        if (audioSession == 0) audioSession = audio.generateAudioSessionId();
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Music", NotificationManager.IMPORTANCE_LOW));
        session = new MediaSession(this, "XMB Music");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { resume(); }
            @Override public void onPause() { pause(); }
            @Override public void onSkipToNext() { next(false); }
            @Override public void onSkipToPrevious() { previous(); }
            @Override public void onStop() { stopAll(); }
        }, main);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes())
                .setOnAudioFocusChangeListener(this::onFocus, main)
                .build();
        lastTick = SystemClock.elapsedRealtime();
        main.post(tick);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(NOTIFICATION, notification());
        String action = intent == null ? null : intent.getAction();
        if (ACTION_START.equals(action) && (pendingEntry != null || pendingTracks != null)) {
            Library.Entry what = pendingEntry;
            List<Library.Track> tracks = pendingTracks;
            int start = pendingStart;
            boolean shuffled = pendingShuffle;
            pendingEntry = null;
            pendingTracks = null;
            if (tracks != null) begin(tracks, start, false);
            else load(what, shuffled);
        } else if (ACTION_COMMAND.equals(action)) {
            String cmd = intent.getStringExtra("cmd");
            if (CMD_TOGGLE.equals(cmd)) { if (playWhenReady) pause(); else resume(); }
            else if (CMD_NEXT.equals(cmd)) next(false);
            else if (CMD_PREVIOUS.equals(cmd)) previous();
            else if (CMD_STOP.equals(cmd)) stopAll();
            else if (CMD_SHUFFLE.equals(cmd)) setShuffle(!shuffle);
            else if (CMD_REPEAT.equals(cmd)) { repeat = (repeat + 1) % 3; publishState(); }
            else if (CMD_JUMP.equals(cmd)) start(intent.getIntExtra("index", index));
        } else if (queue.isEmpty()) {
            stopAll();
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onDestroy() {
        main.removeCallbacks(tick);
        if (screenOn.isHeld()) screenOn.release();
        releasePlayer();
        session.release();
        audio.abandonAudioFocusRequest(focus);
        worker.shutdownNow();
        downloads.shutdownNow();
        running = null;
        state = new State();
        notifyListeners();
        super.onDestroy();
    }

    // ---------------------------------------------------------------- queue

    private void load(Library.Entry what, boolean shuffled) {
        worker.execute(() -> {
            Library lib = Library.current(this);
            List<Library.Track> tracks = lib == null ? null : lib.tracks(what);
            main.post(() -> {
                if (tracks == null || tracks.isEmpty()) {
                    Log.w(TAG, "nothing to play for " + what.title);
                    if (queue.isEmpty()) stopAll();
                    return;
                }
                library = lib;
                begin(tracks, 0, shuffled);
            });
        });
    }

    private void begin(List<Library.Track> tracks, int start, boolean shuffled) {
        if (library == null) {
            worker.execute(() -> {
                Library lib = Library.current(this);
                main.post(() -> {
                    if (lib == null) { stopAll(); return; }
                    library = lib;
                    begin(tracks, start, shuffled);
                });
            });
            return;
        }
        original.clear();
        original.addAll(tracks);
        queue.clear();
        queue.addAll(tracks);
        index = Math.max(0, Math.min(start, queue.size() - 1));
        shuffle = false;
        if (shuffled) setShuffle(true);
        skips = 0;
        start(index);
    }

    /** Shuffle keeps the song playing and shuffles what comes after; off goes back to the list's order. */
    private void setShuffle(boolean on) {
        shuffle = on;
        if (queue.isEmpty()) { publishState(); return; }
        Library.Track current = index >= 0 && index < queue.size() ? queue.get(index) : null;
        queue.clear();
        queue.addAll(original);
        if (on) {
            if (current != null) queue.remove(current);
            Collections.shuffle(queue);
            if (current != null) queue.add(0, current);
            index = 0;
        } else {
            index = Math.max(0, queue.indexOf(current));
        }
        publishState();
    }

    // ---------------------------------------------------------------- playback

    private void start(int i) {
        if (i < 0 || i >= queue.size()) { stopAll(); return; }
        index = i;
        releasePlayer();
        Library.Track t = queue.get(i);
        art = null;
        loadArt(t);
        scrobbled = false;
        listenedMs = 0;
        startedAt = System.currentTimeMillis();
        Library lib = library;
        worker.execute(() -> lib.nowPlaying(t));
        player = new MediaPlayer();
        player.setAudioAttributes(attributes());
        player.setAudioSessionId(audioSession);
        player.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
        player.setOnPreparedListener(mp -> {
            prepared = true;
            skips = 0;
            if (playWhenReady && requestFocus()) mp.start();
            publishState();
            fetchAhead();
        });
        player.setOnCompletionListener(mp -> {
            countListening();
            scrobble(t, true);
            if (repeat == REPEAT_ONE) start(index);
            else next(true);
        });
        player.setOnErrorListener((mp, what, extra) -> {
            Log.w(TAG, "can't play " + t.title + " (" + what + "/" + extra + ")");
            if (++skips > MAX_SKIPS) stopAll(); else next(true);
            return true;
        });
        try {
            File kept = MusicCache.song(this, t);   // downloaded ahead: starts at once, and can seek
            if (kept != null) player.setDataSource(kept.getPath());
            else player.setDataSource(this, lib.stream(t), lib.streamHeaders());
            prepared = false;
            playWhenReady = true;
            player.prepareAsync();
        } catch (IOException | IllegalStateException e) {
            Log.w(TAG, "source", e);
            next(true);
            return;
        }
        publishState();
    }

    /** While this song plays, the next ones download (as many as XMB Settings asks for). */
    private void fetchAhead() {
        Prefs prefs = new Prefs(this);
        int ahead = prefs.songsAhead();
        long limit = prefs.songsLimitMb() * 1024L * 1024L;
        Library lib = library;
        if (ahead <= 0 || lib == null) return;
        for (int i = index + 1; i <= index + ahead && i < queue.size(); i++) {
            Library.Track next = queue.get(i);
            downloads.execute(() -> MusicCache.download(this, lib, next, limit));
        }
    }

    private void resume() {
        if (queue.isEmpty()) return;
        playWhenReady = true;
        if (prepared && requestFocus()) player.start();
        publishState();
    }

    private void pause() {
        playWhenReady = false;
        if (prepared && player.isPlaying()) player.pause();
        publishState();
    }

    /** At the end of the list: around again if repeating, else stop. */
    private void next(boolean auto) {
        if (index + 1 < queue.size()) start(index + 1);
        else if (repeat == REPEAT_ALL || (repeat == REPEAT_ONE && !auto)) start(0);
        else stopAll();
    }

    /** Like a CD player: back to the start of the song, unless it has only just begun. */
    private void previous() {
        if (prepared && player.getCurrentPosition() > 3000) {
            player.seekTo(0);
            publishState();
        } else if (index > 0) {
            start(index - 1);
        } else if (prepared) {
            player.seekTo(0);
        }
    }

    private void stopAll() {
        releasePlayer();
        queue.clear();
        original.clear();
        index = -1;
        session.setActive(false);
        audio.abandonAudioFocusRequest(focus);
        stopForeground(true);
        stopSelf();
    }

    private boolean isPlaying() {
        return prepared && player.isPlaying();
    }

    private void releasePlayer() {
        if (player != null) {
            player.release();
            player = null;
        }
        prepared = false;
    }

    private boolean requestFocus() {
        return audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    /** Another app wants the speakers: pause (a video starting, say), and resume after a short interruption. */
    private void onFocus(int change) {
        switch (change) {
            case AudioManager.AUDIOFOCUS_LOSS:
                pausedByFocus = false;
                pause();
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                if (isPlaying()) { pausedByFocus = true; pause(); }
                break;
            case AudioManager.AUDIOFOCUS_GAIN:
                if (pausedByFocus) { pausedByFocus = false; resume(); }
                break;
            default:
                break;
        }
    }

    private static AudioAttributes attributes() {
        return new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build();
    }

    // ---------------------------------------------------------------- played and scrobbled

    /** Time actually listened (not skipped through), counted once a second while playing. */
    private void countListening() {
        long now = SystemClock.elapsedRealtime();
        if (isPlaying()) listenedMs += now - lastTick;
        lastTick = now;
        if (index < 0 || index >= queue.size() || scrobbled) return;
        Library.Track t = queue.get(index);
        long half = t.durationMs > 0 ? t.durationMs / 2 : SCROBBLE_AFTER_MS;
        if (listenedMs >= Math.min(half, SCROBBLE_AFTER_MS)) scrobble(t, false);
    }

    /** Last.fm's rule: listened to for half its length or four minutes, and never under 30 s. */
    private void scrobble(Library.Track t, boolean finished) {
        if (scrobbled || listenedMs < SCROBBLE_MIN_MS && !(finished && t.durationMs > 0 && t.durationMs < SCROBBLE_MIN_MS)) return;
        scrobbled = true;
        Library lib = library;
        long at = startedAt;
        if (lib != null) worker.execute(() -> lib.played(t, at));
    }

    // ---------------------------------------------------------------- session, state and notification

    private void loadArt(Library.Track t) {
        if (t.image == null) return;
        worker.execute(() -> {
            byte[] b = Jellyfin.fetch(t.image, null);
            Bitmap bmp = b == null ? null : BitmapFactory.decodeByteArray(b, 0, b.length);
            main.post(() -> {
                if (index < 0 || index >= queue.size() || queue.get(index) != t) return;
                art = bmp;
                publishState();
            });
        });
    }

    private void publishState() {
        Library.Track t = index >= 0 && index < queue.size() ? queue.get(index) : null;
        boolean playing = isPlaying(), buffering = t != null && !prepared && playWhenReady;
        int st = t == null ? PlaybackState.STATE_STOPPED : buffering ? PlaybackState.STATE_BUFFERING
                : playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_STOP)
                .setState(st, prepared ? player.getCurrentPosition() : 0, playing ? 1f : 0f)
                .build());
        if (t != null) {
            MediaMetadata.Builder m = new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, t.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, t.artist)
                    .putString(MediaMetadata.METADATA_KEY_ALBUM, t.album)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, t.durationMs)
                    .putLong(MediaMetadata.METADATA_KEY_TRACK_NUMBER, index + 1)
                    .putLong(MediaMetadata.METADATA_KEY_NUM_TRACKS, queue.size());
            if (art != null) m.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art);
            session.setMetadata(m.build());
        }
        session.setActive(t != null);
        // Awake while music plays (or is about to); paused or stopped, the TV may sleep as usual.
        if (playing || buffering) { if (!screenOn.isHeld()) screenOn.acquire(); }
        else if (screenOn.isHeld()) screenOn.release();
        State s = new State();
        s.track = t;
        s.art = art;
        s.playing = playing;
        s.buffering = buffering;
        s.shuffle = shuffle;
        s.repeat = repeat;
        s.index = index;
        s.size = queue.size();
        state = s;
        notifyListeners();
        if (t != null) getSystemService(NotificationManager.class).notify(NOTIFICATION, notification());
    }

    private static void notifyListeners() {
        State s = state;
        for (Listener l : listeners) l.onMusicState(s);
    }

    private Notification notification() {
        Library.Track t = index >= 0 && index < queue.size() ? queue.get(index) : null;
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.xmb_music)
                .setContentTitle(t == null ? "XMB Music" : t.title)
                .setContentText(t == null ? null : t.artist)
                .setLargeIcon(art)
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()))
                .setOngoing(true)
                .build();
    }
}
