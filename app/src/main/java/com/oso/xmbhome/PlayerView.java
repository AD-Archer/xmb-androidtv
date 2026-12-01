package com.oso.xmbhome;

import android.content.Context;
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The music playback screen: cover, song, progress and controls over the visualizer, with the XMB
 * waves still moving behind. Left and Right pick a control, OK presses it; Back returns to the
 * XMB to find something else while the music carries on. Left alone, the words fade and leave
 * the visualizer, as the PS3 did.
 */
final class PlayerView extends FrameLayout implements MusicService.Listener {
    interface Listener { void onPlayerOpened(); void onPlayerClosed(); }

    private static final PathInterpolator EASE = new PathInterpolator(.22f, .61f, .36f, 1f);
    private static final long QUIET_AFTER_MS = 15_000;
    private static final String[] REPEAT = {"Repeat Off", "Repeat All", "Repeat One"};

    private final Listener listener;
    private final float dp;
    private final VisualizerView visualizer;
    private final LinearLayout info, controls;
    private final ImageView cover;
    private final TextView title, artist, album, count, elapsed, total;
    private final View bar, barFill;
    private final TextView[] buttons;
    private final Handler main = new Handler(Looper.getMainLooper());
    private int focused = 2;
    private boolean open, quiet, hadTrack;
    private MusicService.State state = new MusicService.State();

    private final Runnable progress = new Runnable() {
        @Override
        public void run() {
            showProgress();
            main.postDelayed(this, 500);
        }
    };

    private final Runnable goQuiet = () -> setQuiet(true);

    PlayerView(Context c, Listener l) {
        super(c);
        listener = l;
        dp = c.getResources().getDisplayMetrics().density;
        setVisibility(GONE);
        setBackgroundColor(0x99000000);

        visualizer = new VisualizerView(c);
        addView(visualizer, new LayoutParams(-1, -1));

        info = new LinearLayout(c);
        info.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams ilp = new LayoutParams(-1, -2, Gravity.CENTER_VERTICAL);
        ilp.leftMargin = px(90);
        ilp.rightMargin = px(90);
        ilp.bottomMargin = px(60);
        addView(info, ilp);

        cover = new ImageView(c);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), 10 * dp);
            }
        });
        cover.setClipToOutline(true);
        cover.setElevation(12 * dp);
        info.addView(cover, new LinearLayout.LayoutParams(px(230), px(230)));

        LinearLayout words = new LinearLayout(c);
        words.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(0, -2, 1);
        wlp.leftMargin = px(40);
        info.addView(words, wlp);
        count = text(14, .6f);
        words.addView(count);
        title = text(30, 1f);
        title.setEllipsize(TextUtils.TruncateAt.MARQUEE);
        title.setMarqueeRepeatLimit(-1);
        title.setSelected(true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.topMargin = px(6);
        words.addView(title, tlp);
        artist = text(19, .85f);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-1, -2);
        alp.topMargin = px(8);
        words.addView(artist, alp);
        album = text(15, .6f);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
        blp.topMargin = px(4);
        words.addView(album, blp);

        FrameLayout track = new FrameLayout(c);
        LinearLayout.LayoutParams trk = new LinearLayout.LayoutParams(-1, px(3));
        trk.topMargin = px(26);
        words.addView(track, trk);
        bar = new View(c);
        bar.setBackgroundColor(0x40FFFFFF);
        track.addView(bar, new LayoutParams(-1, -1));
        barFill = new View(c);
        barFill.setBackgroundColor(0xE6FFFFFF);
        barFill.setPivotX(0);
        barFill.setScaleX(0);
        track.addView(barFill, new LayoutParams(-1, -1));
        LinearLayout times = new LinearLayout(c);
        LinearLayout.LayoutParams tmp = new LinearLayout.LayoutParams(-1, -2);
        tmp.topMargin = px(6);
        words.addView(times, tmp);
        elapsed = text(13, .7f);
        times.addView(elapsed, new LinearLayout.LayoutParams(0, -2, 1));
        total = text(13, .7f);
        times.addView(total);

        controls = new LinearLayout(c);
        controls.setGravity(Gravity.CENTER);
        LayoutParams clp = new LayoutParams(-1, -2, Gravity.BOTTOM);
        clp.bottomMargin = px(56);
        addView(controls, clp);
        String[] labels = {"⇄  Shuffle", "◀◀", "❚❚", "▶▶", "↻  Repeat Off"};
        buttons = new TextView[labels.length];
        for (int i = 0; i < labels.length; i++) {
            TextView b = text(i == 2 ? 22 : 17, 1f);
            b.setText(labels[i]);
            b.setGravity(Gravity.CENTER);
            b.setPadding(px(22), px(10), px(22), px(10));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, px(50));
            lp.leftMargin = px(8);
            lp.rightMargin = px(8);
            controls.addView(b, lp);
            buttons[i] = b;
        }
    }

    boolean isOpen() { return open; }

    void show(boolean asScreensaver) {
        if (!open) {
            open = true;
            listener.onPlayerOpened();
            setVisibility(VISIBLE);
            setAlpha(0f);
            animate().alpha(1f).setDuration(350).setInterpolator(EASE).start();
            visualizer.setColour(Sky.colour(Sky.now()));
            visualizer.start();
            MusicService.addListener(this);
            main.post(progress);
        }
        if (!MusicService.active()) hadTrack = false;   // the song may still be on its way
        focused = 2;
        showFocus();
        setQuiet(asScreensaver);
        if (!asScreensaver) armQuiet();
    }

    void close() {
        if (!open) return;
        open = false;
        main.removeCallbacks(progress);
        main.removeCallbacks(goQuiet);
        MusicService.removeListener(this);
        animate().alpha(0f).setDuration(250).setInterpolator(EASE).withEndAction(() -> {
            setVisibility(GONE);
            visualizer.stop();
        }).start();
        listener.onPlayerClosed();
    }

    /** Every key while open comes here: the XMB behind doesn't move. */
    boolean onKey(KeyEvent ev) {
        int k = ev.getKeyCode();
        if (ev.getAction() != KeyEvent.ACTION_DOWN) return true;
        armQuiet();
        if (quiet) {   // the first key only brings the words back
            setQuiet(false);
            if (k != KeyEvent.KEYCODE_BACK) return true;
        }
        switch (k) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_DPAD_UP:
                close();
                break;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (focused > 0) { focused--; showFocus(); }
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (focused < buttons.length - 1) { focused++; showFocus(); }
                break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (ev.getRepeatCount() == 0) press(focused);
                break;
            default:
                break;
        }
        return true;
    }

    private void press(int i) {
        String[] cmds = {MusicService.CMD_SHUFFLE, MusicService.CMD_PREVIOUS, MusicService.CMD_TOGGLE,
                MusicService.CMD_NEXT, MusicService.CMD_REPEAT};
        MusicService.command(getContext(), cmds[i]);
        TextView b = buttons[i];
        b.animate().scaleX(.9f).scaleY(.9f).setDuration(70).withEndAction(() ->
                b.animate().scaleX(1f).scaleY(1f).setDuration(140).start()).start();
    }

    @Override
    public void onMusicState(MusicService.State s) {
        main.post(() -> {
            state = s;
            if (s.track == null) {
                if (open && hadTrack) close();   // the music stopped; not merely not started yet
                return;
            }
            hadTrack = true;
            if (s.art != null) cover.setImageBitmap(s.art); else cover.setImageResource(R.drawable.xmb_music);
            title.setText(s.track.title);
            artist.setText(s.track.artist);
            album.setText(s.track.album);
            count.setText((s.index + 1) + " / " + s.size + (s.buffering ? "   ·   Loading…" : ""));
            buttons[2].setText(s.playing || s.buffering ? "❚❚" : "▶");
            buttons[0].setAlpha(s.shuffle ? 1f : .55f);
            buttons[4].setText("↻  " + REPEAT[s.repeat]);
            buttons[4].setAlpha(s.repeat != MusicService.REPEAT_OFF ? 1f : .55f);
            buttons[0].setText(s.shuffle ? "⇄  Shuffle On" : "⇄  Shuffle");
            visualizer.playing = s.playing;
            showFocus();
            showProgress();
        });
    }

    private void showProgress() {
        Library.Track t = state.track;
        if (t == null) return;
        long pos = MusicService.position();
        elapsed.setText(Library.duration(pos));
        total.setText(t.durationMs > 0 ? Library.duration(t.durationMs) : "");
        barFill.setScaleX(t.durationMs > 0 ? Math.min(1f, (float) pos / t.durationMs) : 0f);
    }

    private void showFocus() {
        for (int i = 0; i < buttons.length; i++) {
            boolean on = i == focused;
            if (on) {
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(25 * dp);
                bg.setColor(0x33FFFFFF);
                bg.setStroke(Math.round(dp), 0x66FFFFFF);
                buttons[i].setBackground(bg);
            } else {
                buttons[i].setBackground(null);
            }
            buttons[i].setShadowLayer(on ? 9 * dp : 0, 0, 0, on ? 0xAAFFFFFF : 0);
        }
    }

    private void armQuiet() {
        main.removeCallbacks(goQuiet);
        main.postDelayed(goQuiet, QUIET_AFTER_MS);
    }

    /** Quiet: only the visualizer and a small caption; the screensaver's look. */
    private void setQuiet(boolean q) {
        quiet = q;
        controls.animate().alpha(q ? 0f : 1f).setDuration(q ? 1200 : 300).setInterpolator(EASE).start();
        info.animate().alpha(q ? .35f : 1f).setDuration(q ? 1200 : 300).setInterpolator(EASE).start();
        animateBackground(q ? 0xCC000000 : 0x99000000);
    }

    private void animateBackground(int argb) {
        setBackgroundColor(argb);
    }

    private TextView text(float sp, float alpha) {
        TextView t = new TextView(getContext());
        t.setTypeface(Fonts.regular(getContext()));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(0xFFFFFFFF);
        t.setAlpha(alpha);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setIncludeFontPadding(false);
        return t;
    }

    private int px(float v) { return Math.round(v * dp); }
}
