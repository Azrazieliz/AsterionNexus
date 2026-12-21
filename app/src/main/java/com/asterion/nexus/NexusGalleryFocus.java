package com.asterion.nexus;

/** Visual state only. The witness is a non-authorizing digest of the selected
 * row and revision; this class does not receive paths, credentials or grants. */
public final class NexusGalleryFocus {
    private static final float FIT = 1.01f;
    private static final java.util.regex.Pattern WITNESS = java.util.regex.Pattern.compile("[0-9a-f]{64}");

    public record Frame(float fittedWidth, float fittedHeight, float visibleWidth,
                        float visibleHeight, float centerX, float centerY) {
        public boolean valid() {
            return Float.isFinite(fittedWidth) && fittedWidth > 0f
                && Float.isFinite(fittedHeight) && fittedHeight > 0f
                && Float.isFinite(visibleWidth) && visibleWidth > 0f
                && Float.isFinite(visibleHeight) && visibleHeight > 0f
                && Float.isFinite(centerX) && Float.isFinite(centerY);
        }
    }

    public record Anchor(String witness, float zoom, float x, float y) {
        public boolean valid() {
            return witness != null && WITNESS.matcher(witness).matches()
                && Float.isFinite(zoom) && zoom > FIT
                && Float.isFinite(x) && Math.abs(x) <= .5f
                && Float.isFinite(y) && Math.abs(y) <= .5f;
        }
    }

    public record Placement(float zoom, float x, float y) {}

    public static Anchor capture(String witness, Frame frame, float zoom, float panX, float panY) {
        if (witness == null || !frame.valid() || !Float.isFinite(zoom) || zoom <= FIT
                || !Float.isFinite(panX) || !Float.isFinite(panY)) return null;
        final double w = (double) frame.fittedWidth * zoom;
        final double h = (double) frame.fittedHeight * zoom;
        Anchor result = new Anchor(witness, zoom,
                (float) clamp((frame.centerX - (double) panX) / w, -.5d, .5d),
                (float) clamp((frame.centerY - (double) panY) / h, -.5d, .5d));
        return result.valid() ? result : null;
    }

    public static Placement restore(Anchor anchor, String witness, Frame frame, float maxZoom) {
        if (anchor == null || !anchor.valid() || !anchor.witness.equals(witness)
                || !frame.valid() || !Float.isFinite(maxZoom)) return null;
        float zoom = Math.min(maxZoom, anchor.zoom);
        if (zoom <= FIT) return null;
        double w = (double) frame.fittedWidth * zoom;
        double h = (double) frame.fittedHeight * zoom;
        double x = Math.max(0d, (w - frame.visibleWidth) / 2d);
        double y = Math.max(0d, (h - frame.visibleHeight) / 2d);
        return new Placement(zoom,
                finitePixel(frame.centerX + clamp(-anchor.x * w, -x, x)),
                finitePixel(frame.centerY + clamp(-anchor.y * h, -y, y)));
    }

    private static double clamp(double value, double minimum, double maximum) {
        return Math.max(minimum, Math.min(value, maximum));
    }

    private static float finitePixel(double value) {
        return (float) clamp(value, -Float.MAX_VALUE, Float.MAX_VALUE);
    }

    private NexusGalleryFocus() {}
}
