package com.oso.xmbhome;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.media.audiofx.Visualizer;
import android.util.Log;
import android.view.Choreographer;
import android.view.View;

import java.util.Random;

/**
 * The music visualizer, after the PS3's: ribbons of light in the theme's colour that swell with the
 * bass and ripple with the treble, and sparks thrown up on the beat. It listens to XMB's own music
 * through Android's Visualizer (needs RECORD_AUDIO, granted over ADB); without it, the ribbons
 * still drift gently, so the screen never looks dead.
 */
final class VisualizerView extends View implements Choreographer.FrameCallback {
    private static final String TAG = "XmbVisualizer";
    private static final int BANDS = 24, RIBBONS = 4, SPARKS = 70, POINTS = 48;

    private final float[] bands = new float[BANDS], smooth = new float[BANDS];
    private final float[] sx = new float[SPARKS], sy = new float[SPARKS], svx = new float[SPARKS],
            svy = new float[SPARKS], life = new float[SPARKS];
    private final Paint ribbon = new Paint(Paint.ANTI_ALIAS_FLAG), glow = new Paint(Paint.ANTI_ALIAS_FLAG),
            spark = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final Random random = new Random();
    private Visualizer visualizer;
    private boolean running, live, frameSkip;
    private float bassAvg, energy;
    private long startNanos;
    private int colour = 0xFFFFFF;
    boolean playing;

    VisualizerView(Context c) {
        super(c);
        ribbon.setStyle(Paint.Style.STROKE);
        ribbon.setStrokeCap(Paint.Cap.ROUND);
        glow.setStyle(Paint.Style.STROKE);
        glow.setStrokeCap(Paint.Cap.ROUND);
        spark.setStyle(Paint.Style.FILL);
        // Drawn at half resolution and scaled up, like the waves: a quarter of the pixels to fill,
        // which this TV needs, and the soft glow hides it.
        setLayerType(LAYER_TYPE_HARDWARE, null);
        setPivotX(0);
        setPivotY(0);
        setScaleX(2);
        setScaleY(2);
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        setMeasuredDimension(MeasureSpec.getSize(wSpec) / 2, MeasureSpec.getSize(hSpec) / 2);
    }

    void setColour(int rgb) { colour = rgb; }

    void start() {
        if (running) return;
        running = true;
        startNanos = System.nanoTime();
        attach();
        Choreographer.getInstance().postFrameCallback(this);
    }

    void stop() {
        running = false;
        Choreographer.getInstance().removeFrameCallback(this);
        if (visualizer != null) {
            visualizer.setEnabled(false);
            visualizer.release();
            visualizer = null;
        }
        live = false;
    }

    /** Listens to XMB's music, if allowed; otherwise the ribbons run on their own. */
    private void attach() {
        int sessionId = MusicService.audioSession();
        boolean allowed = getContext().checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        if (sessionId == 0 || !allowed) return;
        try {
            visualizer = new Visualizer(sessionId);
            visualizer.setCaptureSize(Visualizer.getCaptureSizeRange()[0] < 512 ? 512 : Visualizer.getCaptureSizeRange()[0]);
            visualizer.setDataCaptureListener(new Visualizer.OnDataCaptureListener() {
                @Override public void onWaveFormDataCapture(Visualizer v, byte[] wave, int rate) { }
                @Override public void onFftDataCapture(Visualizer v, byte[] fft, int rate) { readFft(fft); }
            }, Visualizer.getMaxCaptureRate() / 2, false, true);
            visualizer.setEnabled(true);
            live = true;
        } catch (RuntimeException e) {
            Log.w(TAG, "no visualizer for session " + sessionId, e);
            visualizer = null;
        }
    }

    /** FFT bins into bands spaced like hearing (more for the lows), each roughly 0 to 1. */
    private void readFft(byte[] fft) {
        int bins = fft.length / 2;
        for (int b = 0; b < BANDS; b++) {
            int lo = (int) Math.max(1, Math.pow(bins, (double) b / BANDS)), hi = (int) Math.max(lo + 1, Math.pow(bins, (double) (b + 1) / BANDS));
            float sum = 0;
            for (int i = lo; i < hi && i < bins; i++) {
                float re = fft[2 * i], im = fft[2 * i + 1];
                sum += (float) Math.hypot(re, im);
            }
            float mag = sum / (hi - lo);
            bands[b] = Math.min(1f, (float) Math.log10(1 + mag) / 2.1f);
        }
    }

    @Override
    public void doFrame(long now) {
        if (!running) return;
        Choreographer.getInstance().postFrameCallback(this);
        frameSkip = !frameSkip;
        if (frameSkip) return;   // 30 fps is plenty, and leaves this TV's GPU room
        float t = (now - startNanos) / 1e9f;
        if (!live) {
            // Nothing to listen to: a slow made-up spectrum, livelier while playing.
            float lift = playing ? .45f : .15f;
            for (int b = 0; b < BANDS; b++) {
                bands[b] = lift * (.5f + .5f * (float) Math.sin(t * (1.3f + b * .21f) + b));
            }
        }
        float bass = 0;
        for (int b = 0; b < BANDS; b++) {
            float k = bands[b] > smooth[b] ? .5f : .12f;   // quick to rise, slow to fall
            smooth[b] += (bands[b] - smooth[b]) * k;
            if (b < 4) bass += smooth[b] / 4;
        }
        energy += (bass - energy) * .2f;
        // A beat: the bass jumping well above its recent level throws up sparks.
        if (bass > bassAvg * 1.35f + .08f) burst(bass);
        bassAvg += (bass - bassAvg) * .05f;
        invalidate();
    }

    private void burst(float strength) {
        int n = 4 + (int) (strength * 10);
        for (int i = 0; i < SPARKS && n > 0; i++) {
            if (life[i] > 0) continue;
            sx[i] = getWidth() * (.15f + .7f * random.nextFloat());
            sy[i] = getHeight() * (.55f + .2f * random.nextFloat());
            svx[i] = (random.nextFloat() - .5f) * 3;
            svy[i] = -(1 + random.nextFloat() * 3.5f * strength);
            life[i] = 1f;
            n--;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w == 0) return;
        float t = (System.nanoTime() - startNanos) / 1e9f;
        float dp = getResources().getDisplayMetrics().density / 2;   // half resolution
        int light = Sky.lift(colour, .55f);
        for (int r = 0; r < RIBBONS; r++) {
            // Each ribbon follows a part of the spectrum: the first the bass, the last the treble.
            int from = r * BANDS / RIBBONS, to = (r + 1) * BANDS / RIBBONS;
            float level = 0;
            for (int b = from; b < to; b++) level += smooth[b];
            level /= (to - from);
            float amp = h * (.04f + level * (.22f - r * .03f));
            float base = h * (.52f + r * .06f), speed = .35f + r * .22f, freq = 1.4f + r * .55f;
            path.reset();
            for (int i = 0; i <= POINTS; i++) {
                float x = (float) i / POINTS;
                // Bands ripple along the ribbon, so its shape follows the music's shape.
                float ripple = smooth[from + (i * (to - from) / (POINTS + 1))] * .35f;
                float y = base + amp * (float) Math.sin(x * freq * 2 * Math.PI + t * speed + r * 1.7f) * (1 + ripple)
                        + amp * .35f * (float) Math.sin(x * 9 + t * (speed * 2.3f));
                if (i == 0) path.moveTo(0, y); else path.lineTo(x * w, y);
            }
            int a = (int) (40 + 150 * Math.min(1f, level + energy * .5f));
            glow.setStrokeWidth((10 + level * 26) * dp);
            glow.setColor(((a / 5) << 24) | light);
            canvas.drawPath(path, glow);
            ribbon.setStrokeWidth((1.2f + level * 2.5f) * dp);
            ribbon.setColor((a << 24) | Sky.lift(colour, .8f));
            canvas.drawPath(path, ribbon);
        }
        for (int i = 0; i < SPARKS; i++) {
            if (life[i] <= 0) continue;
            sx[i] += svx[i];
            sy[i] += svy[i];
            svy[i] += .06f;   // a little gravity, so they arc
            life[i] -= .02f;
            spark.setColor(((int) (Math.max(0, life[i]) * 220) << 24) | 0xFFFFFF);
            canvas.drawCircle(sx[i], sy[i], (1.5f + life[i] * 2.5f) * dp, spark);
        }
    }

    @Override
    public boolean hasOverlappingRendering() {
        return false;
    }
}
