// SPDX-License-Identifier: GPL-3.0-only
package org.emergencenative.host;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Process;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Read the existing engine counters off the render thread. No GPU waits or per-frame UI work. */
final class FrameHud {
    static final String EXTRA = "en.frame_hud";
    private static final Pattern FRAME = Pattern.compile("EN frames 5 s: presented ([0-9]+), median ([0-9.]+) ms, p95 ([0-9.]+) ms");
    private static final Pattern BUSY = Pattern.compile("gpu busy ([0-9]+%)");
    private static final Pattern GPU = Pattern.compile("EN gpu time 5 s: .*?busy median ([0-9.]+) ms");
    private final TextView label;
    private final File log;
    private ScheduledExecutorService worker;

    FrameHud(Activity a, File files) {
        log = new File(files, "logs/stdout.txt");
        label = new TextView(a);
        label.setTextColor(0xffb6ffdb);
        label.setBackgroundColor(0xb510131a);
        label.setTextSize(12);
        label.setTypeface(Typeface.MONOSPACE);
        label.setGravity(Gravity.START);
        label.setVisibility(View.GONE);
        int d = Math.round(8 * a.getResources().getDisplayMetrics().density);
        label.setPadding(d, d / 2, d, d / 2);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        lp.leftMargin = lp.topMargin = d;
        a.addContentView(label, lp);
    }

    void show(boolean on) {
        if (!on) {
            if (worker != null) worker.shutdownNow();
            worker = null;
            label.setVisibility(View.GONE);
        } else if (worker == null) {
            label.setText("FPS  …   CPU  …   GPU  …");
            label.setVisibility(View.VISIBLE);
            worker = Executors.newSingleThreadScheduledExecutor();
            worker.scheduleWithFixedDelay(new Sample(worker), 0, 750, TimeUnit.MILLISECONDS);
        }
    }

    private final class Sample implements Runnable {
        final ScheduledExecutorService owner;
        long offset = -1, lastCpu, lastWall, lastData = SystemClock.elapsedRealtime();
        String frameLine;
        Sample(ScheduledExecutorService owner) { this.owner = owner; }

        @Override public void run() {
            long now = SystemClock.elapsedRealtime();
            try (RandomAccessFile f = new RandomAccessFile(log, "r")) {
                long end = f.length();
                if (offset < 0 || end < offset || end - offset > 65536) {
                    offset = end;
                    lastWall = lastCpu = 0;
                    frameLine = null;
                }
                if (end > offset) {
                    byte[] data = new byte[(int)(end - offset)];
                    f.seek(offset);
                    f.readFully(data);
                    int from = 0;
                    for (int i = 0; i < data.length; i++) if (data[i] == 10) {
                        String line = new String(data, from, i - from, StandardCharsets.UTF_8);
                        from = i + 1;
                        if (line.contains("EN frames 5 s:")) frameLine = line;
                        if (line.contains("EN gpu time 5 s:") && frameLine != null) {
                            update(now, line);
                            frameLine = null;
                        }
                    }
                    offset += from;
                    if (frameLine != null && FRAME.matcher(frameLine).find()) update(now, "");
                }
            } catch (java.io.IOException ignored) { /* log opens when the runtime starts */ }
            if (now - lastData > 11000) {
                post("FPS  …   CPU  …   GPU  …");
                lastData = now;
            }
        }

        private void post(String text) {
            label.post(() -> { if (worker == owner) label.setText(text); });
        }

        private void update(long now, String gpuLine) {
            Matcher frames = FRAME.matcher(frameLine);
            if (!frames.find()) return;
            Matcher gpu = GPU.matcher(gpuLine), busy = BUSY.matcher(frameLine);
            long cpu = Process.getElapsedCpuTime();
            int count = Integer.parseInt(frames.group(1));
            if (count == 0) return;
            // Five-second engine windows. CPU is process CPU summed across cores, normalized to that window.
            if (lastWall == 0 || now - lastWall > 2000) {
                cpuMs = lastWall == 0 || now - lastWall > 8000 ? "--" :
                        String.format(Locale.US, "%.1f", (cpu - lastCpu) * 5000.0 / (now - lastWall) / count);
                lastWall = now;
                lastCpu = cpu;
            }
            lastData = now;
            post(String.format(Locale.US, "%.1f FPS   %s ms   P95 %s ms\nCPUΣ %s ms   GPU %s ms  %s",
                    count / 5.0, frames.group(2), frames.group(3), cpuMs,
                    gpu.find() ? gpu.group(1) : "--", busy.find() ? busy.group(1) : ""));
        }
        String cpuMs = "--";
    }
}
