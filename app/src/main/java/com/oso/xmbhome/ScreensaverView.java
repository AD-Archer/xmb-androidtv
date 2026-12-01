package com.oso.xmbhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * The screensaver: the XMB waves, and, in the Artwork style, backdrops from the Jellyfin library
 * fading one into the next with a slow zoom. A large clock wanders to a new spot every minute, so
 * nothing stays put long enough to mark the screen. Shown by the TV (XmbDream) and as a preview.
 */
final class ScreensaverView extends FrameLayout {
    private static final String TAG = "XmbScreensaver";
    private static final long SLIDE_MS = 14_000, FADE_MS = 2500, MOVE_MS = 60_000;
    private static final PathInterpolator EASE = new PathInterpolator(.22f, .61f, .36f, 1f);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("EEEE d MMMM");

    private final Prefs prefs;
    private final float dp;
    private final WaveView wave;
    private final ImageView[] art = new ImageView[2];
    private final View shade;
    private final LinearLayout words;
    private final TextView clock, date, caption;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Random random = new Random();
    private final List<String[]> slides = new ArrayList<>();   // {picture url, title}
    private int slide = -1, front;
    private boolean running;
    private Thread loader;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            showTime();
            main.postDelayed(this, 10_000);
        }
    };

    private final Runnable move = new Runnable() {
        @Override
        public void run() {
            wander();
            main.postDelayed(this, MOVE_MS);
        }
    };

    private final Runnable next = this::nextSlide;

    ScreensaverView(Context c) {
        super(c);
        prefs = new Prefs(c);
        dp = c.getResources().getDisplayMetrics().density;
        setBackgroundColor(0xFF000000);
        Sky.fixedColour = prefs.colour();
        Sky.followHour = prefs.followHour();
        wave = new WaveView(c);
        addView(wave, new LayoutParams(-1, -1));
        for (int i = 0; i < 2; i++) {
            art[i] = new ImageView(c);
            art[i].setScaleType(ImageView.ScaleType.CENTER_CROP);
            art[i].setAlpha(0f);
            addView(art[i], new LayoutParams(-1, -1));
        }
        shade = new View(c);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.BL_TR,
                new int[] {0xE6000000, 0x66000000, 0x1A000000}));
        shade.setAlpha(0f);
        addView(shade, new LayoutParams(-1, -1));

        words = new LinearLayout(c);
        words.setOrientation(LinearLayout.VERTICAL);
        addView(words, new LayoutParams(-2, -2));
        clock = text(64, .95f);
        clock.setLetterSpacing(.02f);
        words.addView(clock, new LinearLayout.LayoutParams(-2, -2));   // each as wide as its own text
        date = text(18, .75f);
        words.addView(date, new LinearLayout.LayoutParams(-2, -2));
        caption = text(15, .6f);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
        clp.topMargin = Math.round(14 * dp);
        words.addView(caption, clp);
        words.setVisibility(prefs.screensaverClock() ? VISIBLE : GONE);
    }

    void start() {
        if (running) return;
        running = true;
        wave.refreshSky();
        wave.start();
        showTime();
        main.post(tick);
        words.post(this::wander);
        main.postDelayed(move, MOVE_MS);
        if (prefs.screensaverStyle().equals(Prefs.SCREENSAVER_ARTWORK)) loadSlides();
    }

    void stop() {
        running = false;
        wave.stop();
        main.removeCallbacksAndMessages(null);
        if (loader != null) loader.interrupt();
    }

    private void showTime() {
        clock.setText(Sky.now().format(DateTimeFormatter.ofPattern(prefs.clock24() ? "HH:mm" : "h:mm")));
        date.setText(Sky.now().format(DATE));
    }

    /** A new spot for the clock, fading out and back in, anywhere it fits with a margin. */
    private void wander() {
        int w = getWidth() - words.getWidth(), h = getHeight() - words.getHeight();
        if (w <= 0 || h <= 0) return;
        float margin = 60 * dp;
        float x = margin + random.nextFloat() * Math.max(0, w - 2 * margin);
        float y = margin + random.nextFloat() * Math.max(0, h - 2 * margin);
        words.animate().alpha(0f).setDuration(1200).setInterpolator(EASE).withEndAction(() -> {
            words.setTranslationX(x);
            words.setTranslationY(y);
            words.animate().alpha(1f).setDuration(1500).setInterpolator(EASE).start();
        }).start();
    }

    // ---------------------------------------------------------------- artwork

    /** Backdrops of movies and shows, shuffled by the server; asked once per screensaver. */
    private void loadSlides() {
        loader = new Thread(() -> {
            Jellyfin jf = Jellyfin.load(getContext());
            List<String[]> found = new ArrayList<>();
            try {
                String user = jf == null ? null : jf.userId();
                String body = user == null ? null : jf.get("/Items?userId=" + user
                        + "&includeItemTypes=Movie,Series&recursive=true&imageTypes=Backdrop&sortBy=Random&limit=40");
                JSONArray items = body == null ? null : new JSONObject(body).optJSONArray("Items");
                for (int i = 0; items != null && i < items.length(); i++) {
                    JSONObject it = items.getJSONObject(i);
                    found.add(new String[] {jf.url("/Items/" + it.getString("Id")
                            + "/Images/Backdrop?fillWidth=1280&fillHeight=720&quality=80"), it.optString("Name")});
                }
            } catch (Exception e) {
                Log.w(TAG, "artwork", e);
            }
            main.post(() -> {
                if (!running || found.isEmpty()) return;   // no Jellyfin: the waves alone
                slides.addAll(found);
                nextSlide();
            });
        });
        loader.start();
    }

    private void nextSlide() {
        if (!running || slides.isEmpty()) return;
        slide = (slide + 1) % slides.size();
        String[] s = slides.get(slide);
        new Thread(() -> {
            byte[] data = Jellyfin.fetch(s[0], null);
            Bitmap b = null;
            if (data != null) {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inPreferredConfig = Bitmap.Config.RGB_565;   // a quarter less memory, no visible loss here
                b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
            }
            Bitmap pic = b;
            main.post(() -> {
                if (!running) return;
                if (pic == null) { main.postDelayed(next, 1000); return; }
                show(pic, s[1]);
                main.postDelayed(next, SLIDE_MS);
            });
        }).start();
    }

    /** The new picture fades in over the old one and keeps drifting closer until the next. */
    private void show(Bitmap pic, String title) {
        ImageView in = art[1 - front], out = art[front];
        front = 1 - front;
        in.setImageBitmap(pic);
        in.setScaleX(1f);
        in.setScaleY(1f);
        in.setAlpha(0f);
        in.bringToFront();
        shade.bringToFront();
        words.bringToFront();
        in.animate().alpha(1f).setDuration(FADE_MS).setInterpolator(EASE).start();
        in.animate().scaleX(1.08f).scaleY(1.08f).setDuration(SLIDE_MS + FADE_MS).setInterpolator(new LinearInterpolator()).start();
        out.animate().alpha(0f).setDuration(FADE_MS).start();
        shade.animate().alpha(1f).setDuration(FADE_MS).start();
        caption.setText(title);
    }

    private TextView text(float sp, float alpha) {
        TextView t = new TextView(getContext());
        t.setTypeface(Fonts.regular(getContext()));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(0xFFFFFFFF);
        t.setAlpha(alpha);
        t.setSingleLine(true);
        t.setIncludeFontPadding(false);
        t.setShadowLayer(12 * dp, 0, 0, 0x99000000);
        return t;
    }
}
