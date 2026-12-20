package com.asterion.nexus;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/** A display-only bounded view of the already verified K06 original. */
final class NexusMotionViewport {
    private NexusMotionViewport() {}

    private static final class DetailUnavailable extends IllegalArgumentException {
        DetailUnavailable(String message) { super(message); }
    }

    static int sampleSize(int width, int height, int viewport, long allowance) {
        if (width <= 0 || height <= 0 || viewport <= 0 || allowance < 4)
            throw new DetailUnavailable("The selected frame has no available preview budget.");
        for (int sample = 1; ; sample = Math.multiplyExact(sample, 2)) {
            long w = (width + (long)sample - 1) / sample;
            long h = (height + (long)sample - 1) / sample;
            if (w <= viewport && h <= viewport && w <= allowance / (4 * h)) return sample;
            if (sample == 1 << 30)
                throw new DetailUnavailable("The selected frame is too large to preview.");
        }
    }

    interface Display<T> { T decode() throws IOException; }

    /** Only the optional display attempt can become a verified tracking view.
     * Source access and cancellation failures must still reach the caller. */
    static <T> T optionalDetail(Runnable check, Display<T> display) throws IOException {
        check.run();
        try {
            return display.decode();
        } catch (DetailUnavailable | OutOfMemoryError unavailable) {
            check.run();
            return null;
        }
    }

    static Bitmap detail(File exact, int viewport, long allowance, Runnable check) throws IOException {
        return optionalDetail(check, () -> decode(exact, viewport, allowance, check));
    }

    static Bitmap decode(File exact, int viewport, long allowance, Runnable check) throws IOException {
        check.run();
        Bitmap bitmap = null;
        try {
            // Keep the private snapshot open throughout both decode passes.
            // A missing/unreadable snapshot is not display unavailability.
            try (RandomAccessFile held = new RandomAccessFile(exact, "r")) {
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inJustDecodeBounds = true;
                BitmapFactory.decodeFileDescriptor(held.getFD(), null, options);
                options.inSampleSize = sampleSize(options.outWidth, options.outHeight, viewport, allowance);
                options.inPreferredConfig = Bitmap.Config.ARGB_8888;
                options.inScaled = false;
                options.inJustDecodeBounds = false;
                check.run();
                held.seek(0);
                bitmap = BitmapFactory.decodeFileDescriptor(held.getFD(), null, options);
            }
            check.run();
            if (bitmap == null) throw new DetailUnavailable("Cannot preview the selected frame.");
            if (bitmap.getWidth() > viewport || bitmap.getHeight() > viewport ||
                    bitmap.getAllocationByteCount() > allowance)
                throw new DetailUnavailable("The selected frame exceeds the preview budget.");
            return bitmap;
        } catch (IOException | RuntimeException | Error failure) {
            if (bitmap != null) bitmap.recycle();
            throw failure;
        }
    }
}
