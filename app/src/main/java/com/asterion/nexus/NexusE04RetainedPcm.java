package com.asterion.nexus;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.security.MessageDigest;

/** A held exact PCM window from a caller-verified native timed MOV.
 * The application must validate that movie and its retained result before
 * constructing this reader. The append must also match its signed PCM hash. */
final class NexusE04RetainedPcm implements Closeable {
    private final RandomAccessFile input;
    private final long movieBytes, offset;
    private final byte[] expected;
    final NexusE04RetainedPictures pictures;
    final long pcmFrames, durationUs, frameCount;
    final int pcmRate;

    NexusE04RetainedPcm(File source, long movieBytes, long offset, long frames, int rate,
                         String sha, NexusE04RetainedPictures pictures) throws IOException {
        if (!source.isAbsolute() || !source.equals(source.getCanonicalFile()) || !source.isFile()
                || offset < 36 || frames <= 0 || frames > 0xffff_ffffL || rate < 8000 || rate > 65535
                || offset > movieBytes - Math.multiplyExact(frames,4L) - 8
                || !sha.matches("[0-9a-f]{64}"))
            throw new IOException("The verified movie has an invalid soundtrack range");
        this.movieBytes = movieBytes;
        this.offset = offset;
        this.pcmFrames = frames;
        this.pcmRate = rate;
        this.pictures = pictures;
        this.frameCount = pictures.frameCount;
        this.durationUs = pictures.durationUs;
        long authoredFrames = (Math.multiplyExact(frameCount,(long)rate)+pictures.fps-1L)/pictures.fps;
        if (frames != authoredFrames) throw new IOException("The soundtrack lost the exact authored end");
        // Avoid relying on java.util.HexFormat availability on older Android.
        this.expected = new byte[32];
        for (int i=0;i<expected.length;i++)
            expected[i]=(byte)Integer.parseInt(sha.substring(2*i,2*i+2),16);
        RandomAccessFile file = new RandomAccessFile(source,"r");
        try {
            if(file.length()!=movieBytes) throw new IOException("The verified timed movie has changed");
            this.input = file;
        }catch(IOException|RuntimeException|Error failure){
            try { file.close(); } catch(IOException close) {failure.addSuppressed(close);}
            throw failure;
        }
    }

    void readPcm(long first,int frames,byte[] buffer,int at) throws IOException {
        long bytes=4L*frames;
        if(first<0 || frames<=0 || first>pcmFrames-frames || at<0 || bytes>buffer.length-at || input.length()!=movieBytes)
            throw new IOException("The requested PCM window differs from the verified native track");
        input.seek(offset+4L*first);
        input.readFully(buffer,at,(int)bytes);
    }

    void verifyPcm(byte[] digest) throws IOException {
        if(input.length()!=movieBytes || !MessageDigest.isEqual(expected,digest))
            throw new IOException("Copied soundtrack does not match the retained native PCM");
    }

    @Override public void close() throws IOException { input.close(); }
}
