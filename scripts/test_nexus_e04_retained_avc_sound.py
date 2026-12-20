#!/usr/bin/env python3
"""Exercise the actual retained E04 AVC/PCM container bridge with FFmpeg tooling.

No Android codec, extractor, signing or device simulation. javac compiles the
production bridge against the supplied Android SDK; its pure container path
joins real AVC and PCM, and FFprobe/FFmpeg independently reopen the result.
"""
import argparse
import hashlib
import json
from pathlib import Path
import struct
import subprocess
import tempfile


HOST = r"""
package com.asterion.nexus;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.util.Arrays;

public final class E04RetainedMediaHost {
    public static void main(String[] args) throws Exception {
        File original=new File(args[0]).getCanonicalFile(), out=new File(args[1]).getCanonicalFile();
        int w=Integer.parseInt(args[2]), h=Integer.parseInt(args[3]), count=Integer.parseInt(args[4]),
            fps=Integer.parseInt(args[5]), rate=Integer.parseInt(args[6]);
        long offset=Long.parseLong(args[7]), frames=Long.parseLong(args[8]), movieBytes=original.length();
        String sha=args[9];
        byte[] before=Files.readAllBytes(out.toPath());
        NexusE04RetainedPictures pictures=new NexusE04RetainedPictures(w,h,count,fps,
                ()->{ throw new AssertionError("Container merge must not regenerate pictures"); },
                ()->{},()->{});
        try (RandomAccessFile file=new RandomAccessFile(out,"rw")) {
            try(NexusE04RetainedPcm wrong=new NexusE04RetainedPcm(original,movieBytes,offset,frames,rate,
                    (sha.charAt(0)=='0' ? "1" : "0")+sha.substring(1),pictures)){
                try {
                    NexusE04AvcPcmMovie.merge(file,wrong,1<<20,ignored->{},()->{},mix->{});
                    throw new AssertionError("Wrong retained PCM digest admitted");
                } catch(IOException expected) {
                    if(!Arrays.equals(before,Files.readAllBytes(out.toPath())))throw new AssertionError("PCM failure changed stage");
                }
            }
            try (NexusE04RetainedPcm pcm=new NexusE04RetainedPcm(original,movieBytes,offset,frames,rate,sha,pictures)) {
                try {
                    NexusE04AvcPcmMovie.merge(file,pcm,1<<20,ignored->{},()->{},
                            mix->{throw new IOException("injected final readback refusal");});
                    throw new AssertionError("Unverified playback admitted");
                } catch(IOException expected) {
                    if(!"injected final readback refusal".equals(expected.getMessage())) throw expected;
                    if(!Arrays.equals(before,Files.readAllBytes(out.toPath())))throw new AssertionError("Readback failure changed stage");
                }
                NexusE04PcmTrack.Mix mix=NexusE04AvcPcmMovie.merge(file,pcm,1<<20,ignored->{},()->{},m->{
                    if(m.pcmFrames!=frames||m.authoredEndUs!=pictures.durationUs||m.rate!=rate)
                        throw new IOException("Wrong final authored clock");
                });
                System.out.println("EXACT_E04_RETAINED_AVC_PCM="+mix.authoredEndUs);
            }
        }
    }
}
"""


def run(*items, data=None):
    process = subprocess.run([str(x) for x in items], input=data, capture_output=True, timeout=90)
    if process.returncode:
        raise RuntimeError(f"{items[0]} returned {process.returncode}\n{process.stderr.decode(errors='replace')}")
    return process.stdout


def probe(file, *args):
    return json.loads(run("ffprobe", "-v", "error", *args, "-of", "json", file))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("android_jar", type=Path)
    parser.add_argument("--source", type=Path, help="Optional native MOV fixture to reuse instead of synthetic PCM.")
    parser.add_argument("--source-receipt", type=Path, help="The corresponding native-codec fixture JSON.")
    args = parser.parse_args()
    base = Path(__file__).parent.parent / "app/src/main/java/com/asterion/nexus"
    names = ("RetainedPictures", "RetainedPcm", "RetainedCodec", "PcmTrack", "AvcPcmMovie")
    with tempfile.TemporaryDirectory(prefix="nexus-e04-test-") as work:
        d = Path(work).resolve()
        target, original, host = d/"avc-stage.mov", d/"source.mov", d/"E04RetainedMediaHost.java"
        if args.source:
            record = json.loads(args.source_receipt.read_text())
            movie = args.source.read_bytes()
            assert hashlib.sha256(movie).hexdigest() == record["sha256"]
            streams = probe(args.source, "-show_streams")["streams"]
            video, audio = streams
            w, h, count = video["width"], video["height"], int(video["nb_frames"])
            fps = int(video["r_frame_rate"].split("/")[0])
            rate, frames, offset = int(audio["sample_rate"]), record["audioFrames"], record["audioOffset"]
            pcm = movie[offset:offset+4*frames]
            assert hashlib.sha256(pcm).hexdigest() == record["pcmSha256"]
            original.write_bytes(movie)
            # libx264's normal Android-like YUV420 needs even dimensions;
            # a tiny odd-width native fixture can still prove container math.
            pix = "yuv444p" if w % 2 or h % 2 else "yuv420p"
        else:
            w, h, count, fps, rate = 16, 16, 7, 29, 48000
            frames, offset, pix = (count*rate+fps-1)//fps, 52, "yuv420p"
            pcm = b"".join(struct.pack("<hh", (i*71)%32768, -(i*109)%32768-32768) for i in range(frames))
            # The pure range reader consumes only the exact identified PCM
            # extent. Production separately verifies the original MOV.
            original.write_bytes(bytes(offset)+pcm+bytes(8))
        ticks = [(n*1_000_000+fps//2)//fps for n in range(count+1)]
        hold = ticks[-1]-ticks[-2]
        if args.source:
            input_args = ("-i", args.source)
        else:
            input_args = ("-f", "lavfi", "-i", f"testsrc=size={w}x{h}:rate={fps}")
        run("ffmpeg", "-v", "error", "-filter_threads", "1", *input_args, "-map", "0:v:0",
            "-frames:v", count, "-an", "-c:v", "libx264", "-pix_fmt", pix, "-bf", "0",
            "-threads", "1", "-f", "mp4", "-video_track_timescale", "1000000",
            "-enc_time_base", "1:1000000", "-fps_mode", "passthrough",
            "-bsf:v", rf"setts=duration=if(eq(N\,{count-1})\,{hold}\,DURATION)", target)
        def packets():
            return probe(target, "-show_packets", "-show_data_hash", "SHA256", "-select_streams", "v")["packets"]
        before = packets()
        assert [x["pts"] for x in before] == ticks[:-1]
        assert [x["duration"] for x in before] == [z-a for a,z in zip(ticks,ticks[1:])]
        host.write_text(HOST)
        sdk = args.android_jar.resolve(strict=True)
        run("java", "--module", "jdk.compiler/com.sun.tools.javac.Main", "-source", "17", "-target", "17",
            "-classpath", sdk, "-d", d, host, *(base/f"NexusE04{x}.java" for x in names))
        raw_sha = hashlib.sha256(pcm).hexdigest()
        result = run("java", "-cp", d, "com.asterion.nexus.E04RetainedMediaHost", original, target,
                     w,h,count,fps,rate,offset,frames,raw_sha)
        assert f"EXACT_E04_RETAINED_AVC_PCM={ticks[-1]}".encode() in result
        assert packets() == before, "AVC media bytes or authored timestamps changed during mux"
        streams = probe(target, "-show_streams")["streams"]
        assert len(streams) == 2
        video, sound = streams
        assert video["codec_name"] == "h264" and video["duration_ts"] == ticks[-1]
        assert sound["codec_name"] == "pcm_s16le" and sound["channels"] == 2
        assert int(sound["sample_rate"]) == rate and sound["duration_ts"] == frames
        decoded = run("ffmpeg", "-v", "error", "-i", target, "-map", "0:a:0", "-f", "s16le", "pipe:1")
        assert decoded == pcm
        print(f"PASS: {count} unchanged AVC packets; authored end {ticks[-1]} us; {frames} exact stereo frames SHA256 {raw_sha}; rejected copies rolled back")


if __name__ == "__main__":
    main()
