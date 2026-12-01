package com.oso.xmbhome;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * The PS3's side panel: a dark sheet from the right with a short list, for XMB Settings and the
 * Options menu. Pages stack: a setting opens its choices, Back or Left returns.
 */
final class Panel {
    enum After { CLOSE, BACK, STAY }

    static final class Entry {
        final String label;
        String detail;        // the current value, shown dimmed on the right
        Boolean checked;      // a choice (radio) or a toggle: shown as a dot; null for neither
        Runnable action;
        Page sub;             // opens another page instead
        After after = After.CLOSE;

        Entry(String label) { this.label = label; }

        Entry detail(String d) { detail = d; return this; }
        Entry checked(boolean c) { checked = c; return this; }
        Entry then(After a) { after = a; return this; }
        Entry run(Runnable r) { action = r; return this; }
        Entry open(Page p) { sub = p; return this; }
    }

    static final class Page {
        final String title;
        final Supplier<List<Entry>> entries;   // asked again on every refresh, so values stay current
        int selected;
        Mover mover;       // a list you can rearrange: OK picks an entry up, Up/Down carry it, OK puts it down
        boolean moving;

        Page(String title, Supplier<List<Entry>> entries) { this.title = title; this.entries = entries; }

        Page movable(Mover m) { mover = m; return this; }
    }

    interface Mover { void move(int from, int to); }

    interface Listener { void onPanelOpened(); void onPanelClosed(); }

    private static final PathInterpolator EASE = new PathInterpolator(.22f, .61f, .36f, 1f);
    private static final float WIDTH = 400;

    private final Activity activity;
    private final FrameLayout root, sheet;
    private final View scrim;
    private final TextView title;
    private final ScrollView scroll;
    private final LinearLayout list;
    private final Listener listener;
    private final float dp;
    private final List<Page> stack = new ArrayList<>();
    private List<Entry> shown = new ArrayList<>();

    Panel(Activity a, FrameLayout parent, Listener l) {
        activity = a;
        listener = l;
        dp = a.getResources().getDisplayMetrics().density;
        root = new FrameLayout(a);
        root.setVisibility(View.GONE);
        parent.addView(root, new FrameLayout.LayoutParams(-1, -1));

        scrim = new View(a);
        scrim.setBackgroundColor(0x66000000);
        root.addView(scrim, new FrameLayout.LayoutParams(-1, -1));

        sheet = new FrameLayout(a);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] {0x00000000, 0xB0000000, 0xE0000000});
        sheet.setBackground(bg);
        root.addView(sheet, new FrameLayout.LayoutParams(px(WIDTH), -1, Gravity.END));

        title = text(14);
        title.setAlpha(.6f);
        title.setLetterSpacing(.03f);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(-1, -2);
        tlp.topMargin = px(34);
        tlp.leftMargin = px(70);
        sheet.addView(title, tlp);

        scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFocusable(false);
        list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, px(8), 0, px(120));
        scroll.addView(list, new FrameLayout.LayoutParams(-1, -2));
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(-1, -1);
        slp.topMargin = px(64);
        slp.leftMargin = px(56);
        slp.rightMargin = px(28);
        sheet.addView(scroll, slp);
    }

    boolean isOpen() { return !stack.isEmpty(); }

    /** Opens a new panel with this page, replacing anything shown. */
    void show(Page page) {
        boolean wasOpen = isOpen();
        stack.clear();
        stack.add(page);
        render();
        if (wasOpen) return;
        listener.onPanelOpened();
        root.setVisibility(View.VISIBLE);
        scrim.setAlpha(0f);
        scrim.animate().alpha(1f).setDuration(200).setInterpolator(EASE).start();
        sheet.setTranslationX(px(80));
        sheet.setAlpha(0f);
        sheet.animate().translationX(0).alpha(1f).setDuration(220).setInterpolator(EASE).start();
    }

    void close() {
        if (!isOpen()) return;
        stack.clear();
        scrim.animate().alpha(0f).setDuration(160).start();
        sheet.animate().translationX(px(80)).alpha(0f).setDuration(180).setInterpolator(EASE)
                .withEndAction(() -> root.setVisibility(View.GONE)).start();
        listener.onPanelClosed();
    }

    /** Re-reads the current page, e.g. after something it shows changed in the background. */
    void refresh() {
        if (isOpen()) render();
    }

    boolean onKey(KeyEvent ev) {
        if (ev.getAction() != KeyEvent.ACTION_DOWN) return true;
        Page page = stack.get(stack.size() - 1);
        if (page.moving) return carry(page, ev);
        switch (ev.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (page.selected > 0) { page.selected--; focus(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (page.selected < shown.size() - 1) { page.selected++; focus(); }
                return true;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_MENU:
                back();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (ev.getRepeatCount() != 0 || shown.isEmpty()) return true;
                if (page.mover != null && ev.getKeyCode() != KeyEvent.KEYCODE_DPAD_RIGHT) {
                    page.moving = true;   // picked up: Up/Down now carry it
                    render();
                    return true;
                }
                choose(shown.get(page.selected), ev.getKeyCode());
                return true;
            default:
                return true;   // nothing behind the panel reacts while it is open
        }
    }

    /** Moving an entry: Up/Down take it along the list, OK (or Back) puts it down where it is. */
    private boolean carry(Page page, KeyEvent ev) {
        int k = ev.getKeyCode(), to = page.selected;
        if (k == KeyEvent.KEYCODE_DPAD_UP) to--;
        else if (k == KeyEvent.KEYCODE_DPAD_DOWN) to++;
        else if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER
                || k == KeyEvent.KEYCODE_BUTTON_A || k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (ev.getRepeatCount() == 0) {
                page.moving = false;
                render();
            }
            return true;
        }
        if (to != page.selected && to >= 0 && to < shown.size()) {
            page.mover.move(page.selected, to);
            page.selected = to;
            render();
        }
        return true;
    }

    private void choose(Entry e, int key) {
        if (e.sub != null) {
            e.sub.selected = 0;
            stack.add(e.sub);
            render();
            return;
        }
        if (key == KeyEvent.KEYCODE_DPAD_RIGHT) return;   // Right only opens pages
        if (e.action != null) e.action.run();
        if (!isOpen()) return;   // the action closed the panel itself
        switch (e.after) {
            case CLOSE: close(); break;
            case BACK: back(); break;
            case STAY: render(); break;
        }
    }

    private void back() {
        if (stack.size() <= 1) { close(); return; }
        stack.remove(stack.size() - 1);
        render();
    }

    private void render() {
        Page page = stack.get(stack.size() - 1);
        shown = page.entries.get();
        if (shown.isEmpty()) shown.add(new Entry("Nothing here").then(After.BACK));
        page.selected = Math.max(0, Math.min(page.selected, shown.size() - 1));
        title.setText(page.moving ? "Up / Down to move · OK to place" : page.title);
        list.removeAllViews();
        for (Entry e : shown) list.addView(row(e), new LinearLayout.LayoutParams(-1, px(46)));
        focus();
    }

    private View row(Entry e) {
        LinearLayout r = new LinearLayout(activity);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(px(12), 0, px(14), 0);
        TextView mark = text(13);
        mark.setText(e.checked == null ? "" : e.checked ? "●" : "○");
        mark.setAlpha(e.checked != null && e.checked ? 1f : .5f);
        r.addView(mark, new LinearLayout.LayoutParams(px(22), -2));
        TextView label = text(17);
        label.setText(e.label);
        label.setTag("label");
        r.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        String right = e.detail != null ? e.detail : e.sub != null ? "›" : null;
        if (right != null) {
            TextView d = text(15);
            d.setText(right);
            d.setAlpha(.6f);
            d.setMaxWidth(px(150));
            r.addView(d, new LinearLayout.LayoutParams(-2, -2));
        }
        return r;
    }

    private void focus() {
        Page page = stack.get(stack.size() - 1);
        for (int i = 0; i < list.getChildCount(); i++) {
            View r = list.getChildAt(i);
            boolean on = i == page.selected;
            if (on) {
                GradientDrawable hl = new GradientDrawable();
                hl.setCornerRadius(8 * dp);
                hl.setColor(page.moving ? 0x59FFFFFF : 0x2EFFFFFF);   // picked up: brighter, outlined
                if (page.moving) hl.setStroke(Math.round(2 * dp), 0xCCFFFFFF);
                r.setBackground(hl);
            } else {
                r.setBackground(null);
            }
            r.setAlpha(on ? 1f : .7f);
            TextView label = r.findViewWithTag("label");
            label.setShadowLayer(on ? 8 * dp : 0, 0, 0, on ? 0x99FFFFFF : 0);
        }
        View target = list.getChildAt(page.selected);
        if (target != null) {
            scroll.post(() -> scroll.smoothScrollTo(0, Math.max(0, target.getTop() - scroll.getHeight() / 2 + target.getHeight())));
        }
    }

    private TextView text(float sp) {
        TextView t = new TextView(activity);
        t.setTypeface(Fonts.regular(activity));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(0xFFFFFFFF);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setIncludeFontPadding(false);
        return t;
    }

    private int px(float v) { return Math.round(v * dp); }
}
