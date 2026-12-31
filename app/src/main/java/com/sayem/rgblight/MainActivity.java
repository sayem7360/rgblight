package com.sayem.rgblight;

import android.Manifest;
import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.hardware.camera2.*;
import android.hardware.lights.Light;
import android.hardware.lights.LightsManager;
import android.media.*;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;

public class MainActivity extends Activity {
    private final Handler fx = new Handler(Looper.getMainLooper());
    private final Handler ui = new Handler(Looper.getMainLooper());
    private CameraManager cameras;
    private String flashId;
    private int maxLevel = 1, level = 1, speed = 3, color = Color.RED, mode = 0, tick = 0;
    private boolean torchOn, running;
    private volatile boolean listening;
    private Button power;
    private TextView status, picked;
    private LinearLayout root;

    private final CameraManager.TorchCallback torchState = new CameraManager.TorchCallback() {
        @Override public void onTorchModeChanged(String id, boolean on) {
            if (id.equals(flashId)) { torchOn = on; refresh(); }
        }
        @Override public void onTorchModeUnavailable(String id) {
            if (id.equals(flashId)) { torchOn = false; stop(); status.setText("Flash unavailable (camera in use?)"); }
        }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        cameras = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
        findFlash();
        level = maxLevel;
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.BLACK);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(40, 60, 40, 80);
        scroll.addView(root);
        setContentView(scroll);

        text("RGB LIGHT", 28, Color.CYAN);
        status = text("", 14, Color.LTGRAY);
        power = button("", v -> { if (running || torchOn) stop(); else start(); });
        power.setTextSize(24);
        power.setMinHeight(220);

        text("WHITE CAMERA FLASH", 16, Color.MAGENTA);
        slider("Brightness" + (maxLevel > 1 ? "" : " (not supported)"), maxLevel, level, maxLevel > 1, p -> {
            level = p;
            if (torchOn && !running) torch(true);
        });
        slider("Speed (flashing lights can trigger seizures)", 10, speed, true, p -> speed = p);
        String[] modes = {"Steady", "Flashing", "Strobe", "Breathing", "Music beat"};
        for (int i = 0; i < modes.length; i++) {
            final int m = i;
            Button x = button(modes[i], v -> { stop(); mode = m; start(); });
            if (i == 3 && maxLevel <= 1) { x.setEnabled(false); x.setText("Breathing (needs brightness levels)"); }
        }

        text("RING LIGHT COLOUR (EXPERIMENTAL)", 16, Color.MAGENTA);
        text("Android may ignore this colour. The app cannot see or confirm the ring. Rainbow and smooth colour effects are not available.", 13, Color.GRAY);
        root.addView(new Wheel(this), new LinearLayout.LayoutParams(-1, 700));
        picked = text("", 16, color);
        int[] presets = {Color.RED, Color.GREEN, Color.BLUE, 0xFF8000FF, 0xFFFF2D95, Color.CYAN, Color.YELLOW, Color.WHITE};
        String[] names = {"Red", "Green", "Blue", "Purple", "Pink", "Cyan", "Yellow", "White"};
        LinearLayout row = null;
        for (int i = 0; i < presets.length; i++) {
            if (i % 4 == 0) { row = new LinearLayout(this); root.addView(row); }
            final int c = presets[i];
            Button x = new Button(this);
            x.setText(names[i]);
            x.setTextColor(c);
            x.setOnClickListener(v -> pick(c));
            row.addView(x, new LinearLayout.LayoutParams(0, -2, 1));
        }
        button("Test ring: notify in 5 s (lock screen)", v -> testRing());
        button("Open phone settings (find Dynamic Light)", v -> startActivity(new Intent(Settings.ACTION_SETTINGS)));
        text("HARDWARE REPORT\n" + report(), 13, Color.GRAY);
        pick(color);
        refresh();
        cameras.registerTorchCallback(torchState, ui);
    }

    private void findFlash() {
        try {
            for (String id : cameras.getCameraIdList()) {
                CameraCharacteristics c = cameras.getCameraCharacteristics(id);
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                if (Boolean.TRUE.equals(c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE))
                        && facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    flashId = id;
                    if (Build.VERSION.SDK_INT >= 33) {
                        Integer max = c.get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL);
                        if (max != null) maxLevel = max;
                    }
                    return;
                }
            }
        } catch (Exception ignored) { }
    }

    private String report() {
        String s = "Model: " + Build.MODEL + "\nRear flash: " + (flashId != null ? "yes (white)" : "not found")
                + "\nBrightness levels: " + maxLevel + "\nAndroid lights API: ";
        if (Build.VERSION.SDK_INT < 31) return s + "needs Android 12";
        try {
            LightsManager lm = getSystemService(LightsManager.class);
            if (lm.getLights().isEmpty()) return s + "no lights exposed";
            for (Light l : lm.getLights()) s += "\n " + l.getName() + " (type " + l.getType() + ")";
            return s;
        } catch (Exception e) {
            return s + "blocked for normal apps";
        }
    }

    private boolean torch(boolean on) {
        if (flashId == null) return false;
        try {
            if (on && maxLevel > 1 && Build.VERSION.SDK_INT >= 33) cameras.turnOnTorchWithStrengthLevel(flashId, level);
            else cameras.setTorchMode(flashId, on);
            return true;
        } catch (Exception e) {
            running = false;
            listening = false;
            fx.removeCallbacksAndMessages(null);
            status.setText("Flash error: " + e.getMessage());
            return false;
        }
    }

    private void start() {
        if (flashId == null) { status.setText("No controllable rear flash found"); return; }
        if (mode == 4 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
            return;
        }
        if (mode == 0) { torch(true); return; }
        running = true;
        tick = 0;
        refresh();
        if (mode == 4) listen(); else fx.post(effect);
    }

    private final Runnable effect = new Runnable() {
        @Override public void run() {
            if (!running) return;
            long wait;
            if (mode == 1) { torch(tick++ % 2 == 0); wait = 1000 / speed; }
            else if (mode == 2) { boolean on = tick++ % 2 == 0; torch(on); wait = on ? 30 : Math.max(70, 1000 / speed - 30); }
            else {
                int keep = level;
                double phase = (tick++ * 0.04 * speed) % (2 * Math.PI);
                level = 1 + (int) Math.round((keep - 1) * (1 - Math.cos(phase)) / 2);
                torch(true);
                level = keep;
                wait = 60;
            }
            if (running) fx.postDelayed(this, wait);
        }
    };

    private void listen() {
        listening = true;
        new Thread(() -> {
            AudioRecord rec = null;
            try {
                int size = Math.max(2048, AudioRecord.getMinBufferSize(44100, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT));
                rec = new AudioRecord(MediaRecorder.AudioSource.MIC, 44100, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size);
                rec.startRecording();
                short[] buf = new short[1024];
                double avg = 0;
                long last = 0;
                while (listening) {
                    int n = rec.read(buf, 0, buf.length);
                    if (n <= 0) break;
                    double sum = 0;
                    for (int i = 0; i < n; i++) sum += (double) buf[i] * buf[i];
                    double rms = Math.sqrt(sum / n);
                    long now = SystemClock.elapsedRealtime();
                    if (rms > 600 && rms > avg * 1.4 && now - last > 200) {
                        last = now;
                        fx.post(() -> { if (listening) torch(true); });
                        fx.postDelayed(() -> { if (listening) torch(false); }, 80);
                    }
                    avg = avg * 0.95 + rms * 0.05;
                }
            } catch (Exception e) {
                ui.post(() -> { stop(); status.setText("Microphone error"); });
            } finally {
                if (rec != null) rec.release();
            }
        }).start();
    }

    private void stop() {
        running = false;
        listening = false;
        fx.removeCallbacksAndMessages(null);
        torch(false);
        refresh();
    }

    private void testRing() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2);
            return;
        }
        final int c = color;
        status.setText("Lock the screen now and watch the back of the phone");
        ui.postDelayed(() -> {
            NotificationManager nm = getSystemService(NotificationManager.class);
            String id = "ring_" + Integer.toHexString(c);
            NotificationChannel ch = new NotificationChannel(id, "Ring test " + Integer.toHexString(c), NotificationManager.IMPORTANCE_HIGH);
            ch.enableLights(true);
            ch.setLightColor(c);
            nm.createNotificationChannel(ch);
            nm.notify(1, new Notification.Builder(this, id).setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle("Ring light test").setContentText("Did the colour match?").build());
        }, 5000);
    }

    private void pick(int c) {
        color = c;
        picked.setText(String.format("Selected #%06X (not sent yet)", 0xFFFFFF & c));
        picked.setTextColor(c);
    }

    private void refresh() {
        if (power == null) return;
        power.setText(running ? "STOP" : torchOn ? "FLASH ON · TAP TO STOP" : "TURN FLASH ON");
        status.setText("Android reports white flash: " + (torchOn ? "ON" : "OFF"));
        power.setBackground(neon(torchOn ? new int[]{0xFF00E5FF, 0xFFD500F9} : new int[]{0xFF151520, 0xFF202030}));
    }

    private GradientDrawable neon(int[] colors) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, colors);
        g.setCornerRadius(50);
        g.setStroke(3, 0xFF7C4DFF);
        return g;
    }

    private TextView text(String s, int size, int c) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(size); t.setTextColor(c);
        t.setPadding(0, 24, 0, 12);
        root.addView(t);
        return t;
    }

    private Button button(String s, View.OnClickListener l) {
        Button x = new Button(this);
        x.setText(s); x.setTextColor(Color.WHITE); x.setOnClickListener(l);
        x.setBackground(neon(new int[]{0xFF151520, 0xFF25153A}));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(0, 10, 0, 10);
        root.addView(x, p);
        return x;
    }

    private void slider(String label, int max, int value, boolean enabled, java.util.function.IntConsumer f) {
        text(label, 14, Color.WHITE);
        SeekBar s = new SeekBar(this);
        s.setMin(1); s.setMax(Math.max(1, max)); s.setProgress(value); s.setEnabled(enabled);
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar b, int p, boolean user) { if (user) f.accept(p); }
            public void onStartTrackingTouch(SeekBar b) { }
            public void onStopTrackingTouch(SeekBar b) { }
        });
        root.addView(s);
    }

    private class Wheel extends View {
        private final Paint hue = new Paint(1), white = new Paint(1);
        Wheel(Context c) { super(c); }
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            hue.setShader(new SweepGradient(w / 2f, h / 2f, new int[]{Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED}, null));
            white.setShader(new RadialGradient(w / 2f, h / 2f, Math.max(1, Math.min(w, h) / 2f), Color.WHITE, 0x00FFFFFF, Shader.TileMode.CLAMP));
        }
        @Override protected void onDraw(Canvas c) {
            float r = Math.min(getWidth(), getHeight()) / 2f;
            c.drawCircle(getWidth() / 2f, getHeight() / 2f, r, hue);
            c.drawCircle(getWidth() / 2f, getHeight() / 2f, r, white);
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            float dx = e.getX() - getWidth() / 2f, dy = e.getY() - getHeight() / 2f;
            float r = Math.min(getWidth(), getHeight()) / 2f;
            float sat = (float) Math.hypot(dx, dy) / r;
            if (e.getAction() == MotionEvent.ACTION_DOWN && sat > 1) return false;
            getParent().requestDisallowInterceptTouchEvent(true);
            float h = (float) ((Math.toDegrees(Math.atan2(dy, dx)) + 360) % 360);
            pick(Color.HSVToColor(new float[]{h, Math.min(1, sat), 1}));
            return true;
        }
    }

    @Override protected void onStop() {
        if (running) stop();
        super.onStop();
    }

    @Override protected void onDestroy() {
        cameras.unregisterTorchCallback(torchState);
        super.onDestroy();
    }
}
