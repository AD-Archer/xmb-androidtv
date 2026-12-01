package com.oso.xmbhome;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.os.Bundle;
import android.os.SystemClock;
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
import android.widget.Toast;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * An XMB (PS3 firmware 0.83) home screen: a horizontal row of categories, the selected one's items
 * in a vertical column. Layout is in dp on the TV's 960x540 dp screen, matching the mockups.
 */
public class MainActivity extends Activity implements NowPlaying.Listener, Feeds.Listener, Panel.Listener, Menus.Host,
        PlayerView.Listener, MusicService.Listener {
    // Cross-bar geometry (dp).
    private static final float CX = 282, CY = 150, SPACING = 118, FOCUS_Y = 262, BELOW_Y = 346, STEP = 42;
    private static final float ZOOM = 1.06f;               // faint zoom for wake, open and return
    private static final long WAKE_ITEM_DELAY = 400;       // item column after the categories, wake only
    private static final long WAKE_WINDOW_MS = 8000;       // a start this soon after screen-on is a wake
    // Screensaver: after a while without a key (XMB Settings), the menu dims and drifts back a little.
    private static final long IDLE_ANIM_MS = 1000, IDLE_WAKE_MS = 350, PANEL_DIM_MS = 500;
    private static final float IDLE_ALPHA = .3f, IDLE_SCALE = .95f, CLOCK_ALPHA = .9f;

    private static final PathInterpolator MOVE = new PathInterpolator(.2f, .8f, .2f, 1f);
    private static final PathInterpolator FADE = new PathInterpolator(.22f, .61f, .36f, 1f);
    private static final DateTimeFormatter CLOCK_24 = DateTimeFormatter.ofPattern("d/M HH:mm");
    private static final DateTimeFormatter CLOCK_12 = DateTimeFormatter.ofPattern("d/M h:mm a");

    /** The session behind the Music column's Now Playing card, for the Options menu's controls. */
    static NowPlaying.Info lastNowPlaying;

    private float dp;
    private WaveView wave;
    private FrameLayout fg, menu, catLayer, itemLayer;
    private TextView clock, ticker;
    private LinearLayout nowPlayingBox, topBar;
    private NowPlaying nowPlaying;
    private Feeds feeds;
    private Feeds.Snapshot feedSnapshot;
    private NowPlaying.Info nowInfo;
    private Prefs prefs;
    private Panel panel;
    private Menus menus;
    private boolean selectArmed, selectLong, searchOpen;
    private PlayerView player;
    private FrameLayout searchBar;
    private android.widget.EditText searchBox;
    private String libraryName;
    // Music folders open in a column, innermost last; the column's own selection is kept aside.
    private final java.util.Map<String, List<Catalog.Category>> folders = new java.util.HashMap<>();
    private final java.util.Map<String, String> folderBaseKey = new java.util.HashMap<>();
    private final java.util.Map<String, Integer> folderBaseSel = new java.util.HashMap<>();
    private final java.util.concurrent.ExecutorService musicWorker = java.util.concurrent.Executors.newSingleThreadExecutor(),
            coverWorker = java.util.concurrent.Executors.newSingleThreadExecutor();
    private int coverGeneration;
    private java.util.function.Consumer<String> promptDone;
    private String musicShown;   // what the Now Playing column shows, to rebuild only when it changes

    private final List<Catalog.Category> cats = new ArrayList<>();
    private final List<View> catViews = new ArrayList<>();
    private final List<List<Row>> rows = new ArrayList<>();
    private int cat = -1, shownCat = -1;
    private boolean catalogDirty = true, started, launchedApp, animating, opening, idle, overlayOpen, firstStart = true;
    private final android.os.Handler idleHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable goIdle = () -> dimMenu(IDLE_ANIM_MS);
    private long screenOnAt;
    private String playingPkg, playingText;
    private TextView glowing;

    private static final class Row {
        FrameLayout view;
        ImageView icon;
        TextView title, sub;
        Catalog.Item item;
        boolean focused;
    }

    // ---------------------------------------------------------------- lifecycle

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            screenOnAt = SystemClock.uptimeMillis();
            if (started) playWake();   // the screen came on with Home already in front
        }
    };

    private final BroadcastReceiver packageReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            catalogDirty = true;
            if (started) rebuild();
        }
    };

    private final BroadcastReceiver timeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            updateClock();
            wave.refreshSky();
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        dp = getResources().getDisplayMetrics().density;
        prefs = new Prefs(this);
        menus = new Menus(this, this);
        applySky();
        buildViews();
        nowPlaying = new NowPlaying(this, this);
        feeds = new Feeds(this, this);
        applyPreview(getIntent());
        registerReceiver(screenReceiver, new IntentFilter(Intent.ACTION_SCREEN_ON), RECEIVER_NOT_EXPORTED);
        IntentFilter pk = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
        pk.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pk.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pk.addDataScheme("package");
        registerReceiver(packageReceiver, pk, RECEIVER_NOT_EXPORTED);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        applyPreview(intent);
    }

    /**
     * Debug builds: show a fixed date and time, for screenshots of other seasons and hours.
     * adb shell am start -n com.oso.xmbhome/.MainActivity --es preview_time 2026-06-27T15:00
     * (an empty value goes back to the real clock).
     */
    private void applyPreview(Intent intent) {
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0) return;
        String t = intent == null ? null : intent.getStringExtra("preview_time");
        if (t == null) return;
        try {
            Sky.preview = t.isEmpty() ? null : LocalDateTime.parse(t);
        } catch (java.time.format.DateTimeParseException e) {
            return;
        }
        if (clock != null) updateClock();
        if (wave != null) wave.refreshSky();
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        if (catalogDirty) rebuild();
        IntentFilter t = new IntentFilter(Intent.ACTION_TIME_TICK);
        t.addAction(Intent.ACTION_TIME_CHANGED);
        t.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        registerReceiver(timeReceiver, t, RECEIVER_NOT_EXPORTED);
        updateClock();
        wave.refreshSky();
        wave.start();
        nowPlaying.start();
        MusicService.addListener(this);
        feeds.refresh();
        boolean woke = firstStart || SystemClock.uptimeMillis() - screenOnAt < WAKE_WINDOW_MS;
        if (woke) {
            playWake();
            launchedApp = false;
        }
        firstStart = false;
        screenOnAt = 0;
        startGlow();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Here rather than in onStart: TV Settings opens as a translucent panel, so Home is only
        // paused, never stopped, and would stay faded out after the opening animation.
        if (launchedApp) {
            launchedApp = false;
            playReturn();
        }
        wakeFromIdle(overlayOpen);   // back from a Settings panel: undim like waking the screensaver
        overlayOpen = false;
        armIdle();
    }

    @Override
    protected void onPause() {
        idleHandler.removeCallbacks(goIdle);
        super.onPause();
    }

    @Override
    protected void onStop() {
        started = false;
        unregisterReceiver(timeReceiver);
        wave.stop();
        nowPlaying.stop();
        MusicService.removeListener(this);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(screenReceiver);
        unregisterReceiver(packageReceiver);
        super.onDestroy();
    }

    // ---------------------------------------------------------------- views

    private int px(float v) { return Math.round(v * dp); }

    private void buildViews() {
        FrameLayout root = new FrameLayout(this);
        root.setClipChildren(false);
        wave = new WaveView(this);
        root.addView(wave, new FrameLayout.LayoutParams(-1, -1));

        fg = new Flat(this);
        root.addView(fg, new FrameLayout.LayoutParams(-1, -1));
        fg.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            v.setPivotX((r - l) / 2f);
            v.setPivotY((b - t) / 2f);
        });
        // The categories and items: the part the screensaver dims and zooms. The top bar stays
        // outside it, so the clock only dims and Now Playing is left alone.
        menu = new Flat(this);
        fg.addView(menu, new FrameLayout.LayoutParams(-1, -1));
        menu.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            v.setPivotX((r - l) / 2f);
            v.setPivotY((b - t) / 2f);
        });
        catLayer = new Flat(this);
        menu.addView(catLayer, new FrameLayout.LayoutParams(-1, -1));
        itemLayer = new Flat(this);
        menu.addView(itemLayer, new FrameLayout.LayoutParams(-1, -1));

        // Top right: Now Playing ticker, then the clock.
        LinearLayout top = topBar = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        tlp.topMargin = px(30);
        tlp.rightMargin = px(48);
        fg.addView(top, tlp);

        nowPlayingBox = new LinearLayout(this);
        nowPlayingBox.setGravity(Gravity.CENTER_VERTICAL);
        nowPlayingBox.setAlpha(0f);
        ImageView note = new ImageView(this);
        note.setImageResource(R.drawable.xmb_play);
        nowPlayingBox.addView(note, new LinearLayout.LayoutParams(px(22), px(22)));
        ticker = text(15, false);
        ticker.setLetterSpacing(.03f);
        marquee(ticker);
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(-2, -2);
        klp.leftMargin = px(8);
        nowPlayingBox.addView(ticker, klp);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(-2, -2);
        nlp.rightMargin = px(18);
        top.addView(nowPlayingBox, nlp);

        clock = text(15, false);
        clock.setLetterSpacing(.03f);
        clock.setAlpha(CLOCK_ALPHA);
        top.addView(clock);

        player = new PlayerView(this, this);
        root.addView(player, new FrameLayout.LayoutParams(-1, -1));
        buildSearch(root);
        panel = new Panel(this, root, this);

        setContentView(root);
        getWindow().setBackgroundDrawable(null);   // the waves cover every pixel: skip a full-screen fill
        wave.setOnTick(this::breathe);
    }

    private TextView text(float sp, boolean medium) {
        TextView t = new TextView(this);
        t.setTypeface(medium ? Fonts.medium(this) : Fonts.regular(this));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(0xFFFFFFFF);
        t.setSingleLine(true);
        t.setIncludeFontPadding(false);
        return t;
    }

    /** Android's own marquee: holds, scrolls, repeats, with faded edges; only runs when selected. */
    private void marquee(TextView t) {
        t.setEllipsize(TextUtils.TruncateAt.MARQUEE);
        t.setMarqueeRepeatLimit(-1);
        t.setHorizontalFadingEdgeEnabled(true);
        t.setFadingEdgeLength(px(14));
        t.setSelected(true);
    }

    @Override
    public void onFeeds(Feeds.Snapshot s) {
        feedSnapshot = s;
        catalogDirty = true;
        if (started && !opening) rebuild();
    }

    private void rebuild() {
        catalogDirty = false;
        String prevName = cat >= 0 && cat < cats.size() ? cats.get(cat).name : null;
        // Selections by column name and item key: columns and items come and go as feeds answer.
        java.util.Map<String, Integer> prevSel = new java.util.HashMap<>();
        java.util.Map<String, String> prevKey = new java.util.HashMap<>();
        for (Catalog.Category c : cats) {
            if (c.label != null) {   // a folder is showing: the column's own selection was kept aside
                if (folderBaseSel.containsKey(c.name)) prevSel.put(c.name, folderBaseSel.get(c.name));
                if (folderBaseKey.containsKey(c.name)) prevKey.put(c.name, folderBaseKey.get(c.name));
                continue;
            }
            prevSel.put(c.name, c.selected);
            if (c.selected < c.items.size()) prevKey.put(c.name, c.items.get(c.selected).key);
        }
        cats.clear();
        java.util.Set<String> hidden = prefs.hiddenColumns();
        for (Catalog.Category c : Catalog.build(this, feedSnapshot, nowInfo, prefs)) {
            if (!c.items.isEmpty() && !hidden.contains(c.name)) cats.add(c);
        }
        List<String> order = prefs.columnOrder();
        cats.sort((a, b) -> Integer.compare(order.indexOf(a.name), order.indexOf(b.name)));
        for (Catalog.Category c : cats) {
            Integer sel = prevSel.get(c.name);
            if (sel != null) c.selected = Math.min(sel, c.items.size() - 1);
            String key = prevKey.get(c.name);
            for (int i = 0; key != null && i < c.items.size(); i++) {
                if (key.equals(c.items.get(i).key)) c.selected = i;
            }
        }
        for (int i = 0; i < cats.size(); i++) {
            List<Catalog.Category> open = folders.get(cats.get(i).name);
            if (open != null && !open.isEmpty()) cats.set(i, open.get(open.size() - 1));
        }
        String start = startColumn();
        // Opens on Watch once there is something to watch, even if Video came up first.
        if (Prefs.START_AUTO.equals(prefs.startColumn()) && Catalog.VIDEO_NAME.equals(prevName)
                && Catalog.WATCH.equals(start) && !prevSel.containsKey(Catalog.WATCH)) prevName = null;
        cat = -1;
        for (int i = 0; i < cats.size(); i++) {
            String n = cats.get(i).name;
            if (n.equals(prevName) || (prevName == null && n.equals(start))) cat = i;
        }
        if (cat < 0) cat = Math.min(Catalog.VIDEO, cats.size() - 1);

        catLayer.removeAllViews();
        itemLayer.removeAllViews();
        catViews.clear();
        rows.clear();
        for (Catalog.Category c : cats) {
            catViews.add(categoryView(c));
            List<Row> list = new ArrayList<>();
            for (Catalog.Item it : c.items) list.add(rowView(it));
            rows.add(list);
        }
        shownCat = -1;
        layout(false);
    }

    /** The column Home opens on: the one picked in XMB Settings, else Watch if it has anything, else Video. */
    private String startColumn() {
        String pick = prefs.startColumn();
        boolean hasWatch = false;
        for (Catalog.Category c : cats) {
            if (c.name.equals(pick)) return pick;
            hasWatch |= c.name.equals(Catalog.WATCH);
        }
        return hasWatch ? Catalog.WATCH : Catalog.VIDEO_NAME;
    }

    private View categoryView(Catalog.Category c) {
        FrameLayout v = new Flat(this);
        ImageView icon = new ImageView(this);
        icon.setImageResource(c.icon);
        icon.setTag("icon");
        v.addView(icon, new FrameLayout.LayoutParams(px(96), px(96), Gravity.CENTER_HORIZONTAL));
        TextView label = text(17, false);
        label.setText(c.label != null ? c.label : c.name);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setGravity(Gravity.CENTER_HORIZONTAL);
        label.setTag("label");
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2);
        lp.topMargin = px(86);
        v.addView(label, lp);
        catLayer.addView(v, new FrameLayout.LayoutParams(px(120), px(130)));
        return v;
    }

    private Row rowView(Catalog.Item it) {
        Row r = new Row();
        r.item = it;
        r.view = new Flat(this);
        r.icon = new ImageView(this);
        FrameLayout.LayoutParams ilp;
        if (it.icon != 0) {
            r.icon.setImageResource(it.icon);
            ilp = new FrameLayout.LayoutParams(px(100), px(100), Gravity.CENTER_VERTICAL);
            ilp.leftMargin = px(-2);
        } else {
            r.icon.setImageDrawable(it.banner);
            r.icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
            int w = it.isBanner ? 96 : 68, h = it.isBanner ? 54 : 68;   // album covers are square, like icons
            ilp = new FrameLayout.LayoutParams(px(w), px(h), Gravity.CENTER_VERTICAL);
            ilp.leftMargin = px((96 - w) / 2f);
            float radius = (it.isBanner ? 8 : 15) * dp;
            r.icon.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View v, Outline o) {
                    o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
                }
            });
            r.icon.setClipToOutline(true);
        }
        r.view.addView(r.icon, ilp);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        r.title = text(16, false);
        r.title.setText(it.title);
        // Room for the breathing glow without clipping.
        r.title.setPadding(px(6), px(6), px(6), px(6));
        texts.addView(r.title);
        r.sub = text(13, false);
        r.sub.setAlpha(.7f);
        r.sub.setMaxWidth(px(300));
        r.sub.setPadding(px(6), 0, px(6), 0);
        marquee(r.sub);
        r.sub.setVisibility(View.GONE);
        // The title keeps 6 dp of padding so its glow isn't clipped; pull the subtitle up into it,
        // leaving a 1 dp gap under the name.
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-2, -2);
        slp.topMargin = px(-5);
        texts.addView(r.sub, slp);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(px(560), -2, Gravity.CENTER_VERTICAL);
        tlp.leftMargin = px(96 + 16 - 6);
        r.view.addView(texts, tlp);

        itemLayer.addView(r.view, new FrameLayout.LayoutParams(px(700), px(72)));
        return r;
    }

    // ---------------------------------------------------------------- layout and focus

    /** Places categories and items; animate = slide like the XMB, otherwise jump. */
    private void layout(boolean animate) {
        boolean newColumn = cat != shownCat;
        for (int ci = 0; ci < cats.size(); ci++) {
            int d = ci - cat;
            boolean on = d == 0;
            View v = catViews.get(ci);
            float x = px(CX + d * SPACING - 60), y = px(CY - 48);
            View icon = v.findViewWithTag("icon"), label = v.findViewWithTag("label");
            if (animate) {
                v.animate().translationX(x).translationY(y).alpha(on ? 1f : .55f)
                        .setDuration(220).setInterpolator(MOVE).start();
                icon.animate().scaleX(on ? 1f : .72f).scaleY(on ? 1f : .72f).setDuration(220).setInterpolator(MOVE).start();
                label.animate().alpha(on ? 1f : 0f).setDuration(220).start();
            } else {
                v.setTranslationX(x); v.setTranslationY(y); v.setAlpha(on ? 1f : .55f);
                icon.setScaleX(on ? 1f : .72f); icon.setScaleY(on ? 1f : .72f);
                label.setAlpha(on ? 1f : 0f);
            }

            Catalog.Category c = cats.get(ci);
            List<Row> list = rows.get(ci);
            for (int j = 0; j < list.size(); j++) {
                Row r = list.get(j);
                int k = j - c.selected;
                boolean focused = on && k == 0;
                float cy, a;
                if (k == 0) { cy = FOCUS_Y; a = 1f; }
                else if (k > 0) { cy = BELOW_Y + (k - 1) * STEP; a = .55f; }
                else { cy = CY - 78 + (k + 1) * STEP; a = .45f; }
                if (!on || cy < -40 || cy > 580) a = 0f;
                float tx = px(CX - 48 + (on ? 0 : d * SPACING)), ty = px(cy - 36);
                float scale = r.item.icon != 0 ? (focused ? 1f : .54f) : (focused ? 1f : .58f);
                setFocused(r, focused);
                boolean slide = animate && on && !newColumn;
                if (slide) {
                    r.view.animate().translationX(tx).translationY(ty).alpha(a)
                            .setDuration(220).setInterpolator(MOVE).start();
                    r.icon.animate().scaleX(scale).scaleY(scale).setDuration(220).setInterpolator(MOVE).start();
                } else if (animate && !on && r.view.getAlpha() > 0f) {
                    // The column being left travels with its category icon while it fades out.
                    r.view.animate().cancel();
                    r.icon.animate().cancel();
                    r.view.animate().translationX(tx).alpha(0f).setDuration(220).setInterpolator(MOVE).withEndAction(() -> {
                        r.view.setTranslationY(ty);
                        r.icon.setScaleX(scale);
                        r.icon.setScaleY(scale);
                    }).start();
                } else if (animate && on) {
                    // The column arriving comes in with its category icon from where it rested.
                    r.view.animate().cancel();
                    r.icon.animate().cancel();
                    r.view.setTranslationY(ty);
                    r.icon.setScaleX(scale);
                    r.icon.setScaleY(scale);
                    r.view.animate().translationX(tx).alpha(a).setDuration(220).setInterpolator(MOVE).start();
                } else {
                    r.view.animate().cancel();
                    r.icon.animate().cancel();
                    r.view.setTranslationX(tx);
                    r.view.setTranslationY(ty);
                    r.icon.setScaleX(scale);
                    r.icon.setScaleY(scale);
                    if (animate && on) {
                        r.view.setAlpha(0f);
                        r.view.animate().alpha(a).setDuration(220).setInterpolator(FADE).start();
                    } else {
                        r.view.setAlpha(a);
                    }
                }
            }
        }
        shownCat = cat;
        startGlow();
    }

    /** Only touches what changed: a text size or visibility change re-measures the row. */
    private void setFocused(Row r, boolean focused) {
        boolean was = r.focused;
        r.focused = focused;
        if (focused != was) {
            r.title.setTextSize(TypedValue.COMPLEX_UNIT_SP, focused ? 18 : 16);
            if (!focused) r.title.setShadowLayer(0, 0, 0, 0);
        }
        boolean playing = focused && r.item.pkg != null && r.item.pkg.equals(playingPkg) && playingText != null;
        // An item's own line (episode, channel lineup) says more than the guessed "Now Playing".
        String sub = focused && !TextUtils.isEmpty(r.item.sub) ? r.item.sub : playing ? playingText : null;
        if (sub != null && !sub.contentEquals(r.sub.getText())) r.sub.setText(sub);
        int vis = sub != null ? View.VISIBLE : View.GONE;
        if (r.sub.getVisibility() != vis) r.sub.setVisibility(vis);
    }

    /** The focused title breathes: a soft white glow, 2.6 s in and out, ticked by the waves at 30 fps. */
    private void startGlow() {
        TextView target = null;
        if (cat >= 0 && cat < rows.size()) {
            for (Row r : rows.get(cat)) if (r.focused) target = r.title;
        }
        if (target != glowing && glowing != null) glowing.setShadowLayer(0, 0, 0, 0);
        glowing = target;
    }

    private void breathe(double seconds) {
        if (glowing == null) return;
        double p = (seconds % 2.6) / 1.3, f = p <= 1 ? p : 2 - p;
        f = f * f * (3 - 2 * f);   // ease in and out
        // Only the brightness breathes: a changing blur radius would re-blur the text on every
        // frame, which costs more than a whole frame's budget on this TV.
        int alpha = (int) Math.round((.15 + .8 * f) * 255);
        glowing.setShadowLayer(9 * dp, 0, 0, (alpha << 24) | 0xFFFFFF);
    }

    // ---------------------------------------------------------------- transitions

    /** Wake: background fades in, then the icons fade in while zooming out, then the items. */
    private void playWake() {
        animating = true;
        wave.animate().cancel();
        fg.animate().cancel();
        itemLayer.animate().cancel();
        wave.setAlpha(0f);
        fg.setAlpha(0f);
        fg.setScaleX(ZOOM);
        fg.setScaleY(ZOOM);
        itemLayer.setAlpha(0f);
        wave.animate().alpha(1f).setDuration(900).setStartDelay(0).setInterpolator(FADE).start();
        fg.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(700).setStartDelay(700).setInterpolator(FADE).start();
        itemLayer.animate().alpha(1f).setDuration(300).setStartDelay(700 + WAKE_ITEM_DELAY).setInterpolator(FADE)
                .withEndAction(() -> animating = false).start();
    }

    /** Back from an app: the menu settles from slightly larger, the reverse of opening. */
    private void playReturn() {
        animating = true;
        wave.setAlpha(0f);
        fg.setAlpha(0f);
        fg.setScaleX(ZOOM);
        fg.setScaleY(ZOOM);
        itemLayer.setAlpha(1f);
        wave.animate().alpha(1f).setDuration(450).setStartDelay(50).setInterpolator(FADE).start();
        fg.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(450).setStartDelay(150).setInterpolator(FADE)
                .withEndAction(() -> animating = false).start();
    }

    private void skipAnimations() {
        for (View v : new View[] {wave, fg, itemLayer}) {
            v.animate().cancel();
            v.setAlpha(1f);
        }
        fg.setScaleX(1f);
        fg.setScaleY(1f);
        animating = false;
    }

    // ---------------------------------------------------------------- screensaver

    private void armIdle() {
        idleHandler.removeCallbacks(goIdle);
        int minutes = prefs.screensaverMinutes();
        if (minutes > 0) idleHandler.postDelayed(goIdle, minutes * 60_000L);
    }

    /** The screensaver look: the menu dims and drifts back, the clock only dims. */
    private void dimMenu(long ms) {
        if (opening || panel.isOpen() || searchOpen) return;
        if (ms == IDLE_ANIM_MS && MusicService.state().playing && !player.isOpen()) player.show(true);
        idle = true;
        menu.animate().alpha(IDLE_ALPHA).scaleX(IDLE_SCALE).scaleY(IDLE_SCALE)
                .setDuration(ms).setInterpolator(FADE).start();
        clock.animate().alpha(CLOCK_ALPHA * IDLE_ALPHA).setDuration(ms).setInterpolator(FADE).start();
    }

    private void wakeFromIdle(boolean animate) {
        idle = false;
        menu.animate().cancel();
        clock.animate().cancel();
        if (animate) {
            menu.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(IDLE_WAKE_MS).setInterpolator(FADE).start();
            clock.animate().alpha(CLOCK_ALPHA).setDuration(IDLE_WAKE_MS).setInterpolator(FADE).start();
        } else {
            menu.setAlpha(1f);
            menu.setScaleX(1f);
            menu.setScaleY(1f);
            clock.setAlpha(CLOCK_ALPHA);
        }
    }

    // ---------------------------------------------------------------- input

    @Override
    public boolean dispatchKeyEvent(KeyEvent ev) {
        int k = ev.getKeyCode();
        boolean select = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER
                || k == KeyEvent.KEYCODE_NUMPAD_ENTER || k == KeyEvent.KEYCODE_BUTTON_A;
        // The PS3's triangle: the remote's Menu or Info key, a gamepad's Y, or holding OK.
        boolean options = k == KeyEvent.KEYCODE_MENU || k == KeyEvent.KEYCODE_INFO || k == KeyEvent.KEYCODE_BUTTON_Y;
        boolean nav = k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN
                || k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT
                || select || options || k == KeyEvent.KEYCODE_BACK;
        if (ev.getAction() == KeyEvent.ACTION_DOWN) {
            boolean wasIdle = idle;
            armIdle();
            if (wasIdle) {
                wakeFromIdle(true);
                // The first press only wakes the menu: it never moves or opens anything unseen.
                // Over the visualizer, the player takes it instead and brings its words back.
                if (nav && !player.isOpen()) { selectArmed = false; return true; }
            }
        }
        if (preview != null) {
            // The next key pressed ends it, as it would the real one. Not a release: the OK that
            // opened the preview is still being let go of when it starts.
            if (ev.getAction() == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) closePreview();
            return true;
        }
        if (searchOpen) {
            // The search box has the keys (and the TV keyboard); Back closes it.
            if (k == KeyEvent.KEYCODE_BACK) {
                if (ev.getAction() == KeyEvent.ACTION_UP) closeSearch();
                return true;
            }
            return super.dispatchKeyEvent(ev);
        }
        if (!nav) return super.dispatchKeyEvent(ev);
        if (panel.isOpen()) {
            selectArmed = false;   // the press that closes the panel mustn't also open the item behind it
            return panel.onKey(ev);
        }
        if (player.isOpen()) {
            selectArmed = false;
            return player.onKey(ev);
        }
        if (opening) return true;   // the app is about to start
        if (select) return onSelectKey(ev);
        if (ev.getAction() != KeyEvent.ACTION_DOWN) return true;
        if (animating) { skipAnimations(); return true; }
        if (cats.isEmpty()) return true;
        Catalog.Category c = cats.get(cat);
        switch (k) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (c.label != null) closeFolder();   // in a folder, Left goes back up, as on the PS3
                else if (cat > 0) { cat--; layout(true); }   // ends don't wrap
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: if (cat < cats.size() - 1) { cat++; layout(true); } break;
            case KeyEvent.KEYCODE_DPAD_UP: if (c.selected > 0) { c.selected--; layout(true); } break;
            case KeyEvent.KEYCODE_DPAD_DOWN: if (c.selected < c.items.size() - 1) { c.selected++; layout(true); } break;
            case KeyEvent.KEYCODE_BACK: if (c.label != null) closeFolder(); break;   // a home screen never closes
            default: if (options && ev.getRepeatCount() == 0) showOptions(); break;
        }
        return true;
    }

    /** OK opens on release, so that holding it can open the Options menu instead. */
    private boolean onSelectKey(KeyEvent ev) {
        if (ev.getAction() == KeyEvent.ACTION_DOWN) {
            if (ev.getRepeatCount() == 0) {
                selectLong = false;
                if (animating) { skipAnimations(); selectArmed = false; return true; }
                selectArmed = !cats.isEmpty();
            } else if (selectArmed && !selectLong && (ev.getFlags() & KeyEvent.FLAG_LONG_PRESS) != 0) {
                selectLong = true;
                selectArmed = false;
                showOptions();
            }
            return true;
        }
        if (ev.getAction() == KeyEvent.ACTION_UP && selectArmed && !ev.isCanceled()) {
            selectArmed = false;
            Catalog.Category c = cats.get(cat);
            open(c.items.get(c.selected));
        }
        return true;
    }

    private void showOptions() {
        if (cats.isEmpty()) return;
        Catalog.Category c = cats.get(cat);
        Panel.Page page = menus.options(c, c.items.get(c.selected));
        if (page != null) panel.show(page);
    }

    /** The panel covers the top right, where the clock is: the clock steps back while it's open. */
    @Override
    public void onPanelOpened() {
        topBar.animate().alpha(0f).setDuration(160).start();
    }

    @Override
    public void onPanelClosed() {
        topBar.animate().alpha(1f).setDuration(220).start();
        armIdle();
    }

    // ---------------------------------------------------------------- Menus.Host

    @Override public Prefs prefs() { return prefs; }
    @Override public Feeds feeds() { return feeds; }
    @Override public Feeds.Snapshot snapshot() { return feedSnapshot; }
    @Override public void toast(String text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }

    @Override
    public void changed(boolean columns) {
        Library lib = Library.current(this);
        String name = lib == null ? null : lib.name();
        if (!android.text.TextUtils.equals(name, libraryName)) closeAllFolders(Catalog.MUSIC);
        libraryName = name;
        applySky();
        wave.refreshSky();
        updateClock();
        armIdle();
        if (columns) rebuild();
    }

    private void applySky() {
        Sky.fixedColour = prefs.colour();
        Sky.followHour = prefs.followHour();
    }

    /** Swaps an app with its neighbour among the column's apps, and keeps that as the column's order. */
    @Override
    public void move(Catalog.Item it, int delta) {
        Catalog.Category c = cats.get(cat);
        List<String> keys = new ArrayList<>();
        for (Catalog.Item i : c.items) if (i.kind == Catalog.Kind.APP) keys.add(i.key);
        int from = keys.indexOf(it.key), to = from + delta;
        if (from < 0 || to < 0 || to >= keys.size()) return;
        java.util.Collections.swap(keys, from, to);
        prefs.setOrder(c.name, keys);
        rebuild();
    }

    // ---------------------------------------------------------------- music: folders, search, player

    private void openMusic(Catalog.Item it) {
        Library.Entry e = it.entry;
        switch (e.kind) {
            case SEARCH:
                openSearch();
                return;
            case SONG: {
                // The song plays with the rest of the list it's in (the album, the search) after it.
                List<Library.Track> tracks = new ArrayList<>();
                int start = 0;
                for (Catalog.Item i : cats.get(cat).items) {
                    if (i.entry == null || i.entry.kind != Library.Kind.SONG) continue;
                    if (i == it) start = tracks.size();
                    tracks.add(i.entry.track);
                }
                MusicService.play(this, tracks, start);
                showPlayer();
                return;
            }
            case PLAY_ALL:
                MusicService.play(this, e.target, false);
                showPlayer();
                return;
            case SHUFFLE:
                MusicService.play(this, e.target, true);
                showPlayer();
                return;
            case SHUFFLE_LIBRARY:
                MusicService.play(this, e, true);
                showPlayer();
                return;
            default:
                openFolder(e);
        }
    }

    @Override
    public void openFolder(Library.Entry e) {
        if (e.contents != null) { pushFolder(e.title, null, () -> e.contents); return; }
        Library lib = Library.current(this);
        String key = lib == null ? null : lib.name() + ":" + e.kind + ":" + e.id;
        pushFolder(e.title, key, () -> lib == null ? null : lib.children(e));
    }

    /**
     * Opens a folder in the Music column, filled in when the library answers. A folder seen before
     * (cacheKey, if XMB Settings allows) shows at once as it was, and changes only if the server's
     * answer differs.
     */
    private void pushFolder(String title, String cacheKey, java.util.function.Supplier<List<Library.Entry>> load) {
        int col = -1;
        for (int i = 0; i < cats.size(); i++) if (cats.get(i).name.equals(Catalog.MUSIC)) col = i;
        if (col < 0) return;
        cat = col;
        Catalog.Category base = cats.get(col);
        if (base.label == null) {
            folderBaseSel.put(base.name, base.selected);
            if (base.selected < base.items.size()) folderBaseKey.put(base.name, base.items.get(base.selected).key);
        }
        Catalog.Category f = new Catalog.Category(base.name, base.icon);
        f.label = title;
        f.items.add(placeholder("Loading…"));
        folders.computeIfAbsent(base.name, k -> new ArrayList<>()).add(f);
        rebuild();
        String key = prefs.cacheFolders() ? cacheKey : null;
        musicWorker.execute(() -> {
            String kept = key == null ? null : MusicCache.readFolder(this, key);
            List<Library.Entry> keptList = kept == null ? null : MusicCache.fromJson(kept);
            if (keptList != null && !keptList.isEmpty()) idleHandler.post(() -> fillFolder(f, keptList, false));
            List<Library.Entry> fresh = load.get();
            String freshJson = fresh == null ? null : MusicCache.toJson(fresh);
            if (key != null && fresh != null && !fresh.isEmpty()) MusicCache.writeFolder(this, key, freshJson);
            if (keptList != null && !keptList.isEmpty() && (fresh == null || freshJson.equals(kept))) return;
            idleHandler.post(() -> fillFolder(f, fresh, keptList != null && !keptList.isEmpty()));
        });
    }

    /** Fills a folder; on an update, the selection stays on the same item if it's still there. */
    private void fillFolder(Catalog.Category f, List<Library.Entry> list, boolean update) {
        if (!isOpen(f)) return;
        String selectedKey = update && f.selected < f.items.size() ? f.items.get(f.selected).key : null;
        f.items.clear();
        if (list == null) f.items.add(placeholder("Couldn't reach the music library"));
        else if (list.isEmpty()) f.items.add(placeholder("Nothing here"));
        else for (Library.Entry en : list) f.items.add(Catalog.musicItem(en));
        f.selected = 0;
        for (int i = 0; selectedKey != null && i < f.items.size(); i++) {
            if (selectedKey.equals(f.items.get(i).key)) f.selected = i;
        }
        rebuild();
        loadCovers(f);
    }

    private boolean isOpen(Catalog.Category f) {
        List<Catalog.Category> open = folders.get(f.name);
        return open != null && open.contains(f);
    }

    private void closeFolder() {
        Catalog.Category c = cats.get(cat);
        List<Catalog.Category> open = folders.get(c.name);
        if (open == null || open.isEmpty()) return;
        open.remove(open.size() - 1);
        if (open.isEmpty()) folders.remove(c.name);
        coverGeneration++;
        rebuild();
    }

    private void closeAllFolders(String column) {
        folders.remove(column);
        coverGeneration++;
    }

    private static Catalog.Item placeholder(String text) {
        Catalog.Item it = new Catalog.Item();
        it.title = text;
        it.icon = R.drawable.xmb_folder;
        it.key = "placeholder";
        return it;
    }

    /**
     * Covers for a folder's rows, nearest the selection first; the column is redrawn every few
     * covers rather than once per cover, which would re-lay a long column dozens of times.
     */
    private void loadCovers(Catalog.Category f) {
        int generation = ++coverGeneration;
        List<Catalog.Item> todo = new ArrayList<>();
        for (Catalog.Item it : f.items) if (it.image != null && it.banner == null) todo.add(it);
        if (todo.isEmpty()) return;
        coverWorker.execute(() -> {
            int done = 0;
            for (Catalog.Item it : todo) {
                if (generation != coverGeneration) return;
                android.graphics.Bitmap b = Feeds.squareImage(this, it.image);
                if (b == null) continue;
                idleHandler.post(() -> {
                    it.banner = new android.graphics.drawable.BitmapDrawable(getResources(), b);
                    it.icon = 0;
                });
                if (++done % 8 == 0 || done == todo.size()) idleHandler.post(() -> {
                    if (generation == coverGeneration && isOpen(f) && !opening) rebuild();
                });
            }
            idleHandler.post(() -> {
                if (generation == coverGeneration && isOpen(f) && !opening) rebuild();
            });
        });
    }

    /** One line of text from the TV's keyboard: a search, a server address, a password. */
    private void buildSearch(FrameLayout root) {
        searchBar = new FrameLayout(this);
        searchBar.setVisibility(View.GONE);
        searchBar.setBackgroundColor(0x99000000);
        root.addView(searchBar, new FrameLayout.LayoutParams(-1, -1));
        searchBox = new android.widget.EditText(this);
        searchBox.setTypeface(Fonts.regular(this));
        searchBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        searchBox.setTextColor(0xFFFFFFFF);
        searchBox.setHintTextColor(0x88FFFFFF);
        searchBox.setSingleLine(true);
        searchBox.setPadding(px(24), px(14), px(24), px(14));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setCornerRadius(px(28));
        bg.setColor(0x33FFFFFF);
        bg.setStroke(px(1), 0x88FFFFFF);
        searchBox.setBackground(bg);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(px(600), -2, Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        lp.topMargin = px(70);
        searchBar.addView(searchBox, lp);
        searchBox.setOnEditorActionListener((v, action, ev) -> {
            boolean go = action == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                    || action == android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                    || action == android.view.inputmethod.EditorInfo.IME_ACTION_GO
                    || action == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT
                    || (ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER && ev.getAction() == KeyEvent.ACTION_DOWN);
            if (!go) return false;
            String text = v.getText().toString().trim();
            java.util.function.Consumer<String> done = promptDone;
            closeSearch();
            if (done != null && !text.isEmpty()) done.accept(text);
            return true;
        });
    }

    private void openSearch() {
        prompt("Search artists, albums and songs", "", false, android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH,
                q -> pushFolder("\u201C" + q + "\u201D", null, () -> {
                    Library lib = Library.current(this);
                    return lib == null ? null : lib.search(q);
                }));
    }

    private void prompt(String hint, String text, boolean password, int action, java.util.function.Consumer<String> done) {
        promptDone = done;
        searchOpen = true;
        idleHandler.removeCallbacks(goIdle);
        searchBar.setVisibility(View.VISIBLE);
        searchBox.setHint(hint);
        searchBox.setImeOptions(action);
        searchBox.setInputType(password
                ? android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                : android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        searchBox.setTypeface(Fonts.regular(this));   // a password input type resets it
        searchBox.setText(text);
        searchBox.setSelection(text.length());
        searchBox.requestFocus();
        android.view.inputmethod.InputMethodManager imm = getSystemService(android.view.inputmethod.InputMethodManager.class);
        imm.restartInput(searchBox);
        searchBox.post(() -> imm.showSoftInput(searchBox, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT));
    }

    private void closeSearch() {
        searchOpen = false;
        promptDone = null;
        android.view.inputmethod.InputMethodManager imm = getSystemService(android.view.inputmethod.InputMethodManager.class);
        imm.hideSoftInputFromWindow(searchBox.getWindowToken(), 0);
        searchBox.clearFocus();
        searchBar.setVisibility(View.GONE);
        armIdle();
    }

    /** Server, user name, password, one after another; then checked against the server and kept. */
    @Override
    public void signIn(String service) {
        boolean jf = service.equals("jellyfin");
        String name = jf ? "Jellyfin" : "Navidrome";
        String saved = Jellyfin.savedUrl(this, jf ? "jellyfin.json" : "navidrome.json");
        int next = android.view.inputmethod.EditorInfo.IME_ACTION_NEXT, go = android.view.inputmethod.EditorInfo.IME_ACTION_GO;
        panel.close();
        prompt(name + " server address", saved != null ? saved : "https://", false, next, url ->
                prompt(name + " user name", "", false, next, user ->
                        prompt(name + " password", "", true, go, password -> {
                            Toast.makeText(this, "Signing in to " + name + "…", Toast.LENGTH_SHORT).show();
                            musicWorker.execute(() -> {
                                String error = jf ? Jellyfin.signIn(this, url, user, password)
                                        : NavidromeLibrary.signIn(this, url, user, password);
                                idleHandler.post(() -> {
                                    if (error != null) {
                                        Toast.makeText(this, name + ": " + error, Toast.LENGTH_LONG).show();
                                        return;
                                    }
                                    Toast.makeText(this, "Signed in to " + name + " as " + user, Toast.LENGTH_LONG).show();
                                    if (!jf || Library.current(this) == null) prefs.setMusicLibrary(service);
                                    feeds.refreshNow();
                                    changed(true);
                                });
                            });
                        })));
    }

    /** The Now Playing column follows XMB's music: song, playing or paused, shuffle, repeat, Up Next. */
    @Override
    public void onMusicState(MusicService.State s) {
        idleHandler.post(() -> {
            String shown = s.track == null ? null : s.track.id + s.index + s.playing + s.buffering + s.shuffle + s.repeat
                    + s.size + (s.art != null);
            if (android.text.TextUtils.equals(shown, musicShown)) return;
            musicShown = shown;
            catalogDirty = true;
            if (started && !opening) rebuild();
        });
    }

    private ScreensaverView preview;

    @Override
    public void previewScreensaver() {
        panel.close();
        FrameLayout root = (FrameLayout) wave.getParent();
        preview = new ScreensaverView(this);
        root.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        preview.setAlpha(0f);
        preview.animate().alpha(1f).setDuration(600).start();
        preview.start();
    }

    private void closePreview() {
        ScreensaverView v = preview;
        preview = null;
        v.stop();
        v.animate().alpha(0f).setDuration(300).withEndAction(() -> ((FrameLayout) v.getParent()).removeView(v)).start();
        armIdle();
    }

    @Override
    public void showPlayer() {
        player.show(false);
    }

    /** The XMB steps back while the player is in front, and comes back as it was when it closes. */
    @Override
    public void onPlayerOpened() {
        menu.animate().cancel();
        menu.animate().alpha(0f).setDuration(300).setInterpolator(FADE).start();
        nowPlayingBox.animate().alpha(0f).setDuration(300).start();
    }

    @Override
    public void onPlayerClosed() {
        wakeFromIdle(true);
        if (playingText != null) nowPlayingBox.animate().alpha(.75f).setDuration(400).start();
        armIdle();
    }

    /**
     * Opening is the wake in reverse: the items go first, the icons zoom toward the viewer while
     * fading, then the background fades to black, and only then the app starts.
     */
    @Override
    public void open(Catalog.Item it) {
        switch (it.kind) {
            case XMB_SETTINGS:
                panel.show(menus.settings());
                return;
            case MUSIC:
                openMusic(it);
                return;
            case PLAYER:
                showPlayer();
                return;
            case CONTROL:
                MusicService.command(this, it.id);
                return;
            case QUEUE:
                MusicService.jump(this, Integer.parseInt(it.id));
                cats.get(cat).selected = 0;   // to the song card: the song picked is playing now
                layout(true);
                return;
            case NOW_PLAYING:
                if (getPackageName().equals(it.pkg)) {   // XMB's own music: to its playback screen
                    showPlayer();
                } else if (nowInfo != null && nowInfo.controller != null) {
                    if (nowInfo.playing) nowInfo.controller.getTransportControls().pause();
                    else nowInfo.controller.getTransportControls().play();
                }
                return;
            default:
                break;
        }
        if (it.intent == null) return;   // a placeholder: "Loading…", "Nothing here"
        if (it.overlay) {
            // Display and Sound open as a panel over Home: no fade-out; Home dims and drifts back
            // behind the panel exactly like the screensaver, and comes back when it closes.
            overlayOpen = true;
            dimMenu(PANEL_DIM_MS);
            try {
                startActivity(new Intent(it.intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (ActivityNotFoundException | SecurityException e) {
                overlayOpen = false;
                wakeFromIdle(true);
                Toast.makeText(this, "Can't open " + it.title, Toast.LENGTH_SHORT).show();
            }
            return;
        }
        opening = true;
        animating = true;
        itemLayer.animate().alpha(0f).setDuration(200).setStartDelay(0).setInterpolator(FADE).start();
        fg.animate().alpha(0f).scaleX(ZOOM).scaleY(ZOOM).setDuration(380).setStartDelay(100).setInterpolator(FADE).start();
        wave.animate().alpha(0f).setDuration(400).setStartDelay(250).setInterpolator(FADE)
                .withEndAction(() -> launch(it)).start();
    }

    private void launch(Catalog.Item it) {
        Bundle anim = ActivityOptions.makeCustomAnimation(this, R.anim.app_enter, 0).toBundle();
        try {
            startActivity(new Intent(it.intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), anim);
        } catch (ActivityNotFoundException | SecurityException e) {
            Intent fb = it.fallbackPkg != null ? getPackageManager().getLeanbackLaunchIntentForPackage(it.fallbackPkg) : null;
            if (fb == null) {
                opening = false;
                skipAnimations();
                Toast.makeText(this, "Can't open " + it.title, Toast.LENGTH_SHORT).show();
                return;
            }
            startActivity(fb.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), anim);
        }
        opening = false;
        launchedApp = true;
        if (it.pkg != null) nowPlaying.launched(it.pkg);
    }

    // ---------------------------------------------------------------- clock and now playing

    private void updateClock() {
        clock.setText(Sky.now().format(prefs.clock24() ? CLOCK_24 : CLOCK_12));
    }

    @Override
    public void onNowPlaying(NowPlaying.Info info) {
        // The Music column's card follows the session: rebuild when it comes, goes or changes song.
        boolean cardChanged = info == null || nowInfo == null
                ? (info != null && info.controller != null) != (nowInfo != null && nowInfo.controller != null)
                : !info.sameAs(nowInfo);
        nowInfo = info;
        lastNowPlaying = info;
        playingPkg = info == null ? null : info.pkg;
        playingText = info == null || !info.playing ? null : info.text;
        String text = playingText;
        if (text == null) {
            nowPlayingBox.animate().alpha(0f).setDuration(400).start();
        } else {
            if (!text.contentEquals(ticker.getText())) ticker.setText(text);
            // As wide as a short title ("So What — Miles Davis"); longer text scrolls inside it.
            Paint p = ticker.getPaint();
            int cap = (int) Math.ceil(p.measureText("So What — Miles Davis"));
            int need = (int) Math.ceil(p.measureText(text));
            ticker.getLayoutParams().width = need > cap ? cap : LinearLayout.LayoutParams.WRAP_CONTENT;
            ticker.requestLayout();
            ticker.setSelected(true);
            nowPlayingBox.animate().alpha(.75f).setDuration(400).start();
        }
        if (cardChanged) {
            catalogDirty = true;
            if (started && !opening) rebuild();
        } else if (cat >= 0 && cat < rows.size()) {
            for (Row r : rows.get(cat)) setFocused(r, r.focused);
        }
        panel.refresh();
    }
}
