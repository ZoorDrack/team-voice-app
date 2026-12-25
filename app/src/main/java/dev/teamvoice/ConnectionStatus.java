package dev.teamvoice;

import android.app.AlertDialog;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.Locale;

import static dev.teamvoice.Ui.*;

final class ConnectionStatus {
    private static final int COUNT = 36;
    private static final int GOOD = 0xff3ce8a3;
    private final ArrayDeque<double[]> samples = new ArrayDeque<>();
    private final TextView[] values = new TextView[4];
    private final View[] charts = new View[3];
    private AlertDialog dialog;
    private double deviation;
    private long idle = -1;
    int revision;

    void accept(JSONObject data) {
        if (samples.size() == COUNT) samples.removeFirst();
        samples.addLast(new double[]{data.optDouble("incoming"), data.optDouble("outgoing"), data.optDouble("ping")});
        deviation = data.optDouble("deviation");
        idle = data.optLong("idle", -1);
        revision++;
        if (dialog != null) redraw();
    }

    void dismiss() { if (dialog != null) dialog.dismiss(); }

    void reset() {
        samples.clear();
        idle = -1;
        revision++;
        if (dialog != null) dialog.dismiss();
    }

    String ping() {
        if (samples.isEmpty() || !Double.isFinite(samples.getLast()[2])) return "—";
        return Math.round(samples.getLast()[2]) + " мс";
    }

    void show(Ui ui) {
        if (dialog != null) return;
        android.widget.ScrollView scroll = new android.widget.ScrollView(ui.activity);
        scroll.addView(build(ui));
        dialog = new AlertDialog.Builder(ui.activity).setView(scroll)
                .setPositiveButton("Закрыть", null).create();
        dialog.setOnDismissListener(d -> {
            dialog = null;
            java.util.Arrays.fill(charts, null);
            java.util.Arrays.fill(values, null);
        });
        dialog.show();
    }

    LinearLayout build(Ui ui) {
        LinearLayout body = ui.line(true);
        ui.pad(body, 14, 14);
        body.setBackgroundColor(PANEL);
        ui.add(body, ui.text("Статус подключения", 19, TEXT, true), 36);
        String[] names = {"↓   Входящие потери", "↑   Исходящие потери", "↔   Пинг", "◷   Время простоя"};
        for (int i = 0; i < names.length; i++) {
            ui.gap(body, 8);
            LinearLayout container = ui.line(true);
            container.setBackground(ui.box(BG, 10, 0));
            LinearLayout row = ui.line(false);
            ui.pad(row, 10, 9);
            ui.fill(row, ui.text(names[i], 13, SUB, false));
            values[i] = ui.text("—", 13, TEXT, true);
            values[i].setGravity(Gravity.END);
            row.addView(values[i]);
            ui.add(container, row, 0);
            if (i < 3) {
                int metric = i;
                charts[i] = new View(ui.activity) {
                    final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
                    @Override protected void onDraw(Canvas canvas) {
                        float step = getWidth() / (float) COUNT;
                        int index = COUNT - samples.size();
                        paint.setColor(LINE);
                        canvas.drawRect(0, getHeight()-ui.dp(2), getWidth(), getHeight(), paint);
                        for (double[] sample : samples) {
                            double value = sample[metric];
                            float x = index++ * step;
                            if (!Double.isFinite(value)) continue;
                            double ratio = value / (metric == 2 ? 300.0 : 10.0);
                            paint.setColor(ratio < .25 ? GOOD : ratio < .6 ? AMBER : RED);
                            float h = Math.max(ui.dp(2), (float) Math.min(1,ratio) * getHeight());
                            canvas.drawRect(x, getHeight()-h, x+step*.82f, getHeight(), paint);
                        }
                    }
                };
                ui.add(container, charts[i], 26);
            }
            ui.add(body, container, 0);
        }
        redraw();
        return body;
    }

    private void redraw() {
        if (samples.isEmpty()) return;
        double[] last = samples.getLast();
        for (int i = 0; i < 2; i++) {
            values[i].setText(Double.isFinite(last[i]) ?
                    String.format(Locale.ROOT, "%.1f %%", last[i]) : "—");
        }
        values[2].setText(Double.isFinite(deviation) ?
                String.format(Locale.ROOT, "%s ± %.1f", ping(), deviation) : ping());
        values[3].setText(idle < 0 ? "—" : String.format(Locale.ROOT, "%02d:%02d:%02d",
                idle / 3600, idle / 60 % 60, idle % 60));
        for (View chart : charts) chart.invalidate();
    }
}
