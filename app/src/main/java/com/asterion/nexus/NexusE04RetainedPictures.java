package com.asterion.nexus;

import java.io.IOException;
import java.util.Objects;

/** The existing retained full-frame APNG clock, not a native movie admission.
 * It carries no file paths, result authority or substitute soundtrack. */
final class NexusE04RetainedPictures {
    interface CheckedFrame {
        byte[] next() throws IOException;
    }
    final int width, height, fps;
    final long frameCount, durationUs;
    private final CheckedFrame frames;
    private final Runnable finish, recheck;
    private long index;
    private boolean completed;

    NexusE04RetainedPictures(int width, int height, int count, int fps, CheckedFrame frames,
                             Runnable finish, Runnable recheck) {
        if(width<=0 || height<=0 || count<=0 || fps<=0 || fps>65535)
            throw new IllegalArgumentException("Invalid retained E04 picture clock");
        this.width=width;
        this.height=height;
        this.fps=fps;
        this.frameCount=count;
        this.durationUs=tick(count);
        this.frames=Objects.requireNonNull(frames);
        this.finish=Objects.requireNonNull(finish);
        this.recheck=Objects.requireNonNull(recheck);
    }
    private long tick(long frame) {
        // Round each rational endpoint independently. Never accumulate a
        // rounded frame step, including the final frame's authored hold.
        return (Math.multiplyExact(frame,1_000_000L)+fps/2)/fps;
    }
    long at(long ordinal) throws IOException {
        if(ordinal<0 || ordinal>=frameCount) throw new IOException("Unexpected E04 picture ordinal");
        return tick(ordinal);
    }
    byte[] nextPng(long ordinal) throws IOException {
        if(completed || ordinal!=index || ordinal>=frameCount)
            throw new IOException("The retained E04 picture stream moved");
        byte[] png=frames.next();
        if(png==null || png.length==0) throw new IOException("The retained E04 picture is missing");
        index++;
        return png;
    }
    void finishPictures() throws IOException {
        if(completed || index!=frameCount) throw new IOException("The retained E04 picture stream is incomplete");
        finish.run();
        completed=true;
    }
    void verifyUnchanged() throws IOException {
        if(!completed) throw new IOException("The retained E04 picture stream was not checked");
        recheck.run();
    }
}
