package com.asterion.nexus;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ColorSpace;
import android.media.MediaCodec;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.view.Surface;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Objects;

/**
 * Pushes full-size frames from an admitted retained E04 sequence into an already
 * configured encoder. Rate hints are not a clock: each buffer uses its
 * authored microsecond timestamp. Use one encoder thread, drain MediaCodec
 * between submissions, and verify the completed MP4 before publication.
 */
final class NexusE04RetainedSurface implements AutoCloseable {
    private static final int RECORDABLE_ANDROID = 0x3142;
    private static final String VERTEX =
            "attribute vec2 p; attribute vec2 uv; varying vec2 tex;"
            + "void main(){tex=uv; gl_Position=vec4(p,0.0,1.0);}";
    private static final String FRAGMENT =
            "precision mediump float; varying vec2 tex; uniform sampler2D frame;"
            + "uniform vec3 matte; void main(){vec4 c=texture2D(frame,tex);"
            + "gl_FragColor=vec4(c.rgb+matte*(1.0-c.a),1.0);}";
    private final Thread owner = Thread.currentThread();
    private final NexusE04RetainedPictures source;
    private final MediaCodec encoder;
    private final Runnable check;
    private final Integer matte;
    // Bitmap rows begin at the top; EGL viewport coordinates at the bottom.
    private final FloatBuffer quad = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private EGLDisplay display = EGL14.EGL_NO_DISPLAY;
    private EGLContext context = EGL14.EGL_NO_CONTEXT;
    private EGLSurface window = EGL14.EGL_NO_SURFACE;
    private Surface input;
    private int program, texture;
    private long submitted, lastUs = -1;
    private boolean initialized, failed, ended, closed;

    /**
     * Call after configure(COLOR_FormatSurface), before starting the encoder.
     * If no opaque matte is supplied, non-opaque pixels are refused instead
     * of silently flattening the user's animation. The lossless movie stays.
     */
    static NexusE04RetainedSurface open(NexusE04RetainedPictures source, MediaCodec encoder,
                                     Integer matteArgb, Runnable check) throws IOException {
        require(EGL14.EGL_NO_CONTEXT.equals(EGL14.eglGetCurrentContext()),
                "E04 encoding requires its own graphics thread");
        require(matteArgb == null || (matteArgb >>> 24) == 255, "An E04 video background must be opaque");
        NexusE04RetainedSurface frames = new NexusE04RetainedSurface(source, encoder, matteArgb, check);
        try {
            frames.initialize();
            return frames;
        } catch (IOException | RuntimeException | Error cause) {
            try { frames.close(); } catch (RuntimeException close) { cause.addSuppressed(close); }
            throw cause;
        }
    }

    private NexusE04RetainedSurface(NexusE04RetainedPictures source, MediaCodec encoder, Integer matte, Runnable check) {
        this.source = Objects.requireNonNull(source);
        this.encoder = Objects.requireNonNull(encoder);
        this.matte = matte;
        this.check = Objects.requireNonNull(check);
    }

    private void initialize() throws IOException {
        check.run();
        input = encoder.createInputSurface();
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        require(!EGL14.EGL_NO_DISPLAY.equals(display), "No E04 graphics display is available");
        int[] version = new int[2];
        initialized = EGL14.eglInitialize(display, version, 0, version, 1);
        require(initialized && EGL14.eglBindAPI(EGL14.EGL_OPENGL_ES_API), "Could not initialize E04 graphics");
        int[] attributes = {
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            RECORDABLE_ANDROID, 1, EGL14.EGL_NONE
        };
        EGLConfig[] configurations = new EGLConfig[1];
        int[] value = new int[1];
        require(EGL14.eglChooseConfig(display, attributes, 0, configurations, 0, 1, value, 0)
                && value[0] == 1, "This phone has no recordable E04 surface");
        EGLConfig config = configurations[0];
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
                new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        require(!EGL14.EGL_NO_CONTEXT.equals(context), "Could not open the E04 graphics context");
        window = EGL14.eglCreateWindowSurface(display, config, input, new int[]{EGL14.EGL_NONE}, 0);
        require(!EGL14.EGL_NO_SURFACE.equals(window) && EGL14.eglMakeCurrent(display, window, window, context),
                "Could not connect E04 to the video encoder");
        require(EGL14.eglQuerySurface(display, window, EGL14.EGL_WIDTH, value, 0) && value[0] == source.width
                && EGL14.eglQuerySurface(display, window, EGL14.EGL_HEIGHT, value, 0) && value[0] == source.height,
                "This encoder changed the authored E04 canvas size");
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, value, 0);
        require(source.width <= value[0] && source.height <= value[0], "This phone cannot encode the full E04 canvas");
        program = GLES20.glCreateProgram();
        int vert = shader(GLES20.GL_VERTEX_SHADER, VERTEX);
        try {
            int frag = shader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT);
            try {
                GLES20.glAttachShader(program, vert);
                GLES20.glAttachShader(program, frag);
                GLES20.glBindAttribLocation(program, 0, "p");
                GLES20.glBindAttribLocation(program, 1, "uv");
                GLES20.glLinkProgram(program);
                GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, value, 0);
                require(value[0] == GLES20.GL_TRUE, "Could not link the E04 image program");
            } finally { GLES20.glDeleteShader(frag); }
        } finally { GLES20.glDeleteShader(vert); }
        GLES20.glUseProgram(program);
        GLES20.glGenTextures(1, value, 0);
        texture = value[0];
        require(texture != 0, "Could not reserve an E04 texture");
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        int color = matte == null ? 0 : matte;
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "frame"), 0);
        GLES20.glUniform3f(GLES20.glGetUniformLocation(program, "matte"),
                ((color >>> 16) & 255) / 255f, ((color >>> 8) & 255) / 255f, (color & 255) / 255f);
        quad.put(new float[]{-1,-1,0,1, 1,-1,1,1, -1,1,0,0, 1,1,1,0}).position(0);
        GLES20.glEnableVertexAttribArray(0);
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 16, quad);
        quad.position(2);
        GLES20.glEnableVertexAttribArray(1);
        GLES20.glVertexAttribPointer(1, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glViewport(0, 0, source.width, source.height);
        validGl();
    }

    private static int shader(int type, String body) throws IOException {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, body);
        GLES20.glCompileShader(shader);
        int[] status = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0);
        if (status[0] != GLES20.GL_TRUE) {
            GLES20.glDeleteShader(shader);
            throw new IOException("Could not compile the E04 image program");
        }
        return shader;
    }

    /** Returns false when all exact input pictures have been submitted. */
    boolean queueNext() throws IOException {
        current();
        if (submitted == source.frameCount) return false;
        try {
            long pts = source.at(submitted);
            require(pts > lastUs, "E04 input timeline changed");
            byte[] png = source.nextPng(submitted);
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inScaled = false;
            options.inPremultiplied = true;
            options.inPreferredConfig = Bitmap.Config.ARGB_8888;
            options.inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB);
            Bitmap image = BitmapFactory.decodeStream(new ByteArrayInputStream(png), null, options);
            require(image != null, "Could not decode the exact retained E04 picture");
            try {
                require(image.getWidth() == source.width && image.getHeight() == source.height,
                        "The decoded E04 canvas changed");
                if (matte == null && image.hasAlpha()) checkOpaque(image);
                check.run();
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, image, 0);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                validGl();
                require(EGLExt.eglPresentationTimeANDROID(display, window, Math.multiplyExact(pts, 1000))
                        && EGL14.eglSwapBuffers(display, window), "Could not submit the exact E04 frame timestamp");
            } finally { image.recycle(); }
            submitted++;
            lastUs = pts;
            return true;
        } catch (IOException | RuntimeException failure) {
            failed = true;
            throw failure;
        }
    }

    /** The muxer separately retains the authored end, not the last start. */
    void end() throws IOException {
        current();
        require(submitted == source.frameCount, "E04 encoding has unsubmitted pictures");
        source.finishPictures();
        check.run();
        encoder.signalEndOfInputStream();
        ended = true;
    }

    private void checkOpaque(Bitmap image) throws IOException {
        int[] row = new int[source.width];
        for (int y = 0; y < source.height; y++) {
            check.run();
            image.getPixels(row, 0, source.width, 0, y, source.width, 1);
            for (int pixel : row) require((pixel >>> 24) == 255,
                    "The authored E04 image is transparent. Preserve the original or choose an opaque export background.");
        }
    }

    private void current() throws IOException {
        require(Thread.currentThread() == owner && !failed && !ended && !closed
                && context.equals(EGL14.eglGetCurrentContext()), "The E04 encoder is no longer available");
        check.run();
    }

    private static void validGl() throws IOException {
        require(GLES20.glGetError() == GLES20.GL_NO_ERROR, "The E04 graphics driver could not retain the exact canvas");
    }

    @Override public void close() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Close E04 on its encoder thread");
        if (closed) return;
        closed = true;
        try {
            if (initialized) {
                if (!EGL14.EGL_NO_CONTEXT.equals(context) && context.equals(EGL14.eglGetCurrentContext())) {
                    if (texture != 0) GLES20.glDeleteTextures(1, new int[]{texture}, 0);
                    if (program != 0) GLES20.glDeleteProgram(program);
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                }
                if (!EGL14.EGL_NO_SURFACE.equals(window)) EGL14.eglDestroySurface(display, window);
                if (!EGL14.EGL_NO_CONTEXT.equals(context)) EGL14.eglDestroyContext(display, context);
                EGL14.eglTerminate(display);
                EGL14.eglReleaseThread();
            }
        } finally { if (input != null) input.release(); }
    }

    private static void require(boolean valid, String message) throws IOException {
        if (!valid) throw new IOException(message);
    }
}
