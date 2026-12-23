package org.asterion.runtime;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import java.util.Locale;
import java.util.function.IntConsumer;

/** Inline, read-only view over a bounded immutable result. No package or model reference. */
final class InitialRecognitionPanel extends LinearLayout {
    private final InitialRecognitionObservation data;
    private final TextView values, legend, vectors, sample;
    private final Heatmap map;
    private final SeekBar cursor, page;
    private final String[] layers = {"Mask logits", "Relative inverse depth", "Depth variance"};
    private final String[] fields = {"Class logits", "Landmark triples", "Features"};
    private int region, layer, field;
    private boolean refreshing;

    InitialRecognitionPanel(Context context, InitialRecognitionObservation data) {
        super(context);
        this.data = data;
        setOrientation(VERTICAL);
        int inset = dp(8);
        setPadding(inset, inset, inset, inset);
        String mode = "native-conditioning".equals(data.role) ? "With cue" :
                "observation-correction".equals(data.role) ? "With disputed reading" : "Image and brief";
        label(mode + " · " + data.width + " × " + data.height + " cells", 16);
        label("Region slots are model queries, not a count of subjects. Values are uncalibrated.", 14);
        String[] names = new String[data.queries];
        for (int i = 0; i < names.length; i++) names[i] = "Region " + (i + 1) + " of " + names.length;
        chooser("Region query", names, i -> { region = i; render(); });
        chooser("Observed field", layers, i -> { layer = i; render(); });
        map = new Heatmap(context);
        addView(map, new LinearLayout.LayoutParams(-1, dp(200)));
        legend = label("", 13);
        sample = label("", 15);
        sample.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        cursor = slider("Grid cell, row by row", data.width * data.height - 1, i -> selectCell(i));
        values = label("", 14);
        chooser("Raw fields for this region", fields, i -> { field = i; renderVectors(); });
        vectors = label("", 14);
        page = slider("Raw values page", 0, i -> renderVectors());
        label("Source · " + data.mime + " · " + data.size + " bytes\nSHA-256 · " + data.sha, 12);
        render();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private TextView label(String text, int sp) {
        TextView view = new TextView(getContext());
        view.setTextSize(sp);
        view.setText(text);
        view.setPadding(0, dp(4), 0, dp(4));
        addView(view);
        return view;
    }

    private void chooser(String label, String[] choices, IntConsumer changed) {
        Spinner spinner = new Spinner(getContext());
        spinner.setContentDescription(label);
        spinner.setAdapter(new ArrayAdapter<>(getContext(), android.R.layout.simple_spinner_dropdown_item, choices));
        spinner.setMinimumHeight(dp(48));
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onNothingSelected(AdapterView<?> parent) {}
            @Override public void onItemSelected(AdapterView<?> parent, View v, int index, long id) {
                if (map != null && page != null && index >= 0 && index < choices.length) changed.accept(index);
            }
        });
        addView(spinner);
    }

    private SeekBar slider(String label, int max, IntConsumer changed) {
        SeekBar bar = new SeekBar(getContext());
        bar.setContentDescription(label);
        bar.setMax(max);
        bar.setMinimumHeight(dp(48));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar view) {}
            @Override public void onStopTrackingTouch(SeekBar view) {}
            @Override public void onProgressChanged(SeekBar view, int value, boolean fromUser) {
                if (!refreshing) changed.accept(value);
            }
        });
        addView(bar);
        return bar;
    }

    private static String number(float value) {
        return String.format(Locale.ROOT, "%.5g", value);
    }

    private static String vector(float[] raw, int start, int count) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < count; i++) {
            if (i > 0) text.append("  ·  ");
            text.append(number(raw[start + i]));
        }
        return text.toString();
    }

    private void renderVectors() {
        float[] raw = field == 0 ? data.classes : field == 1 ? data.landmarks : data.features;
        int length = raw.length / data.queries;
        int stride = field == 1 ? 3 : 6;
        int last = (length - 1) / stride;
        refreshing = true;
        page.setMax(last);
        page.setVisibility(last == 0 ? GONE : VISIBLE);
        refreshing = false;
        int offset = Math.min(last, page.getProgress()) * stride;
        int shown = Math.min(stride, length - offset);
        String range = field == 1 ? "Landmark " + (offset / 3 + 1) + " of " + length / 3 :
                (offset + 1) + "–" + (offset + shown) + " of " + length;
        vectors.setText(range + "\n" + vector(raw, region * length + offset, shown));
    }

    private void render() {
        float[] raw = layer == 0 ? data.masks : layer == 1 ? data.depth : data.depthVariance;
        int offset = layer == 0 ? region * data.width * data.height : 0;
        float scale = 0;
        for (float value : raw) scale = Math.max(scale, Math.abs(value));
        map.set(raw, offset, scale);
        String scope = layer == 0 ? "Same scale across regions" : "Whole image, all regions";
        legend.setText(scope + "\nBlue: negative · Dark: zero · Gold: positive\nLargest magnitude: " + number(scale));
        selectCell(cursor.getProgress());
        values.setText("Region " + (region + 1) + " · Knownness logit " + number(data.knownness[region]) +
                "\nBox\n" + vector(data.boxes, region * 4, 4) + "\nBox variance\n" + vector(data.variance, region * 4, 4));
        renderVectors();
    }

    private void selectCell(int cell) {
        map.cell = cell;
        map.invalidate();
        sample.setText(layers[layer] + " · row " + (cell / data.width + 1) + ", column " + (cell % data.width + 1) +
                "\n" + Float.toString(map.raw[map.start + cell]));
    }

    static int color(float raw, float scale) {
        float t = scale == 0 ? 0 : Math.min(1, Math.abs(raw) / scale);
        int high = raw < 0 ? 0x54b8ff : 0xffc04b;
        return Color.rgb(19 + Math.round(((high >> 16) - 19) * t),
                27 + Math.round((((high >> 8) & 255) - 27) * t),
                40 + Math.round(((high & 255) - 40) * t));
    }

    private final class Heatmap extends View {
        private final Bitmap pixels = Bitmap.createBitmap(data.width, data.height, Bitmap.Config.ARGB_8888);
        private final Paint stroke = new Paint();
        private final RectF grid = new RectF();
        private float[] raw;
        private int start, cell;

        Heatmap(Context context) {
            super(context);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setColor(Color.WHITE);
            stroke.setStrokeWidth(dp(2));
            // The adjacent seek bar and live label give non-touch access to every cell.
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void set(float[] raw, int offset, float scale) {
            this.raw = raw;
            start = offset;
            int[] colors = new int[data.width * data.height];
            for (int i = 0; i < colors.length; i++) colors[i] = color(raw[offset + i], scale);
            pixels.setPixels(colors, 0, data.width, 0, 0, data.width, data.height);
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float step = Math.min(getWidth() / (float)data.width, getHeight() / (float)data.height);
            float x = (getWidth() - data.width * step) / 2, y = (getHeight() - data.height * step) / 2;
            grid.set(x, y, getWidth() - x, getHeight() - y);
            canvas.drawBitmap(pixels, null, grid, null);
            float left = x + (cell % data.width) * step, top = y + (cell / data.width) * step;
            canvas.drawRect(left, top, left + step, top + step, stroke);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            float x = event.getX(), y = event.getY();
            if (!grid.contains(x, y)) return false;
            if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                int column = Math.min(data.width - 1, (int)((x - grid.left) * data.width / grid.width()));
                int row = Math.min(data.height - 1, (int)((y - grid.top) * data.height / grid.height()));
                cursor.setProgress(row * data.width + column);
                performClick();
            }
            return true;
        }

        @Override public boolean performClick() {
            super.performClick();
            return true;
        }
    }
}
