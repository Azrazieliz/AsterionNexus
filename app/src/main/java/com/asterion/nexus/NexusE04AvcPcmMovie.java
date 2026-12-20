package com.asterion.nexus;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongConsumer;

/** Joins one admitted E04 AVC video stage and the same result's native
 * PCM. Existing video payload and chunk offsets are never relocated.
 * Only an exclusively owned, unpublished stage may be passed here. */
final class NexusE04AvcPcmMovie {
    private static final long UINT = 0xffff_ffffL;
    private static final long MOVIE_SCALE = 1_000_000;
    private static final int BUFFER = 64 * 1024;
    private static final int FTYP = 0x66747970, QT = 0x71742020, FREE = 0x66726565;
    private static final int MOOV = 0x6d6f6f76, MDAT = 0x6d646174, MVHD = 0x6d766864;
    private static final int TRAK = 0x7472616b, TKHD = 0x746b6864, EDTS = 0x65647473, ELST = 0x656c7374;
    private static final int MDIA = 0x6d646961, HDLR = 0x68646c72, VIDE = 0x76696465;
    private static final int MDHD = 0x6d646864, MINF = 0x6d696e66, STBL = 0x7374626c;
    private static final int STSD = 0x73747364, STSZ = 0x7374737a, STTS = 0x73747473, CTTS = 0x63747473;
    private static final int STCO = 0x7374636f, CO64 = 0x636f3634;
    private static final int AVC1 = 0x61766331, AVC3 = 0x61766333;
    private static final int UDTA = 0x75647461, META = 0x6d657461, IODS = 0x696f6473;
    private static final int SKIP = 0x736b6970, WIDE = 0x77696465;

    private NexusE04AvcPcmMovie() {}

    /** Host entry: the caller holds the application's private staging lease.
     * The final file must reopen as exact AVC and the native PCM before return. */
    static NexusE04PcmTrack.Mix append(File staging, NexusE04RetainedPcm source, long maximumBytes,
                                      int maximumPcmPacketBytes, LongConsumer room, Runnable check) throws IOException {
        require(staging.isAbsolute() && staging.equals(staging.getCanonicalFile()) && staging.isFile(),
                "The E04 movie needs its exact private AVC stage");
        try (RandomAccessFile file = new RandomAccessFile(staging, "rw")) {
            return merge(file, source, maximumBytes, room, check, mix -> {
                NexusE04RetainedCodec.verifyVideo(staging, source.pictures, true, check);
                NexusE04PcmTrack.verifyStereo(staging, source, mix, maximumPcmPacketBytes, check);
            });
        }
    }

    interface Verify { void readback(NexusE04PcmTrack.Mix mix) throws IOException; }

    /** Package-local to permit independent offline container verification. */
    static NexusE04PcmTrack.Mix merge(RandomAccessFile file, NexusE04RetainedPcm source, long maximumBytes,
                                      LongConsumer room, Runnable check, Verify verify) throws IOException {
        require(source.pcmFrames > 0, "The retained E04 movie has no native soundtrack");
        long initial = file.length();
        require(initial > 0 && initial <= maximumBytes, "The E04 video stage exceeds its admitted extent");
        // This is the unfragmented, single-video layout produced by our AVC
        // encoder. Refuse unrelated or relocatable indexing formats.
        List<Atom> top = children(file, 0, initial, check, FTYP, MOOV, MDAT, FREE, SKIP, WIDE);
        Atom ftyp = one(top, FTYP);
        require(ftyp.at == 0 && ftyp.header == 8 && ftyp.bytes >= 20 && ftyp.bytes % 4 == 0,
                "Invalid E04 video brand box");
        Atom moov = one(top, MOOV), mdat = one(top, MDAT);
        List<Atom> movie = children(file, moov.payload(), moov.end(), check, MVHD, TRAK, UDTA, META, IODS, FREE, SKIP);
        Atom mvhd = one(movie, MVHD), trak = one(movie, TRAK);
        List<Atom> video = children(file, trak.payload(), trak.end(), check, TKHD, EDTS, MDIA, UDTA, META, FREE, SKIP);
        Atom tkhd = one(video,TKHD), edts = optional(video,EDTS), mdia = one(video,MDIA);
        verifyTables(file, mdia, mdat, source, check);

        file.seek(mvhd.payload());
        int movieVersion = fullVersion(file.readInt());
        long created = clock(file, movieVersion), changed = clock(file, movieVersion);
        long oldScale = u32(file), movieDuration = clock(file,movieVersion);
        require(oldScale > 0 && near(movieDuration, oldScale, source.durationUs),
                "The AVC movie clock does not match the authored E04 end");
        byte[] movieTail = tail(file,mvhd,80);

        file.seek(tkhd.payload());
        int videoFlags = file.readInt();
        int videoVersion = fullVersion(videoFlags);
        long videoCreated = clock(file,videoVersion), videoChanged = clock(file,videoVersion);
        long videoId = u32(file);
        int reserved = file.readInt();
        long videoDuration = clock(file,videoVersion);
        require(videoId > 0 && near(videoDuration,oldScale,source.durationUs),
                "The video track header lost the E04 presentation end");
        byte[] videoTail = tail(file,tkhd,60);
        long audioId = videoId == 1 ? 2 : 1;
        long nextId = Math.addExact(Math.max(videoId,audioId),1);
        require(nextId <= UINT, "No unused E04 audio track identifier");
        putWord(movieTail, movieTail.length - 4, (int) nextId);

        byte[] newMovie = box(MVHD, out -> {
            out.writeInt(1 << 24); out.writeLong(created); out.writeLong(changed);
            out.writeInt((int) MOVIE_SCALE); out.writeLong(source.durationUs); out.write(movieTail);
        });
        byte[] newVideo = box(TKHD, out -> {
            out.writeInt(1 << 24 | videoFlags & 0x00ff_ffff);
            out.writeLong(videoCreated); out.writeLong(videoChanged);
            out.writeInt((int) videoId); out.writeInt(reserved);
            out.writeLong(source.durationUs); out.write(videoTail);
        });
        byte[] newEdit = edts == null ? null : edit(file,edts,oldScale,source.durationUs,check);

        byte[] brand = quickTime(ftyp.bytes);
        file.seek(0);
        byte[] originalBrand = new byte[brand.length];
        file.readFully(originalBrand);
        boolean headersChanged = false;
        try {
            file.seek(initial);
            NexusE04PcmTrack.Mix mix = NexusE04PcmTrack.append(file, source, maximumBytes, room, check);
            byte[] audio = mix.track(audioId,MOVIE_SCALE);
            long videoBody = replaceLength(trak.payloadBytes(), tkhd.bytes, newVideo.length);
            if (edts != null) videoBody = replaceLength(videoBody, edts.bytes, newEdit.length);
            long movieBody = replaceLength(moov.payloadBytes(), mvhd.bytes, newMovie.length);
            movieBody = replaceLength(movieBody, trak.bytes, wireLength(videoBody));
            movieBody = Math.addExact(movieBody, audio.length);
            long newMoov = wireLength(movieBody);
            long appendAt = file.getFilePointer();
            require(newMoov <= maximumBytes && appendAt <= maximumBytes - newMoov, "E04 movie metadata exceeds the approved extent");
            room.accept(newMoov);
            byte[] block = new byte[BUFFER];
            writeBoxHeader(file, MOOV, movieBody);
            for (Atom row : movie) {
                check.run();
                if (row == mvhd) file.write(newMovie);
                else if (row == trak) {
                    writeBoxHeader(file, TRAK, videoBody);
                    for (Atom child : video) {
                        if (child == tkhd) file.write(newVideo);
                        else if (child == edts) file.write(newEdit);
                        else copy(file,child,block,check);
                    }
                } else copy(file,row,block,check);
            }
            file.write(audio);
            require(file.getFilePointer() == appendAt + newMoov && file.length() == appendAt + newMoov,
                    "The combined E04 movie changed while writing its index");

            // Retire the old moov without changing its extent. Existing
            // stco/co64 still address their original AVC bytes exactly.
            check.run();
            headersChanged = true;
            file.seek(moov.at + 4);
            file.writeInt(FREE);
            file.seek(0);
            file.write(brand);
            file.getFD().sync();
            check.run();
            verify.readback(mix);
            check.run();
            return mix;
        } catch (IOException | RuntimeException | Error cause) {
            try {
                if (headersChanged) {
                    file.seek(0); file.write(originalBrand);
                    file.seek(moov.at + 4); file.writeInt(MOOV);
                }
                file.setLength(initial);
                file.seek(initial);
                file.getFD().sync();
            } catch (IOException | RuntimeException rollback) { cause.addSuppressed(rollback); }
            throw cause;
        }
    }

    private static void verifyTables(RandomAccessFile file, Atom mdia, Atom mdat,
                                     NexusE04RetainedPcm source, Runnable check) throws IOException {
        List<Atom> media = children(file, mdia.payload(), mdia.end(), check, MDHD, HDLR, MINF,
                UDTA, META, FREE, SKIP);
        Atom handler = one(media,HDLR);
        require(handler.payloadBytes() >= 12, "Invalid E04 video handler");
        file.seek(handler.payload() + 8);
        require(file.readInt() == VIDE, "The E04 video stage contains a non-video track");
        Atom mdhd = one(media,MDHD);
        file.seek(mdhd.payload());
        int version = fullVersion(file.readInt());
        require(mdhd.payloadBytes() == (version == 1 ? 36 : 24), "Invalid E04 video media clock");
        clock(file,version); clock(file,version);
        long scale = u32(file), mediaDuration = clock(file,version);
        require(scale > 0 && near(mediaDuration,scale,source.durationUs),
                "The AVC media clock lost the E04 presentation end");

        Atom minf = one(media,MINF);
        Atom stbl = one(children(file,minf.payload(),minf.end(),check), STBL);
        List<Atom> table = children(file,stbl.payload(),stbl.end(),check);
        Atom stsd = one(table,STSD), stsz = one(table,STSZ);
        long descriptions = tableEntries(file,stsd,0);
        require(descriptions == 1, "The E04 video must have one sample description");
        Atom avc = atom(file,stsd.payload()+8,stsd.end());
        require((avc.type == AVC1 || avc.type == AVC3) && avc.end() == stsd.end(),
                "The E04 video does not have an AVC sample description");
        require(stsz.payloadBytes() >= 12, "Missing E04 AVC size table");
        file.seek(stsz.payload());
        require(file.readInt() == 0, "Invalid E04 AVC size table");
        long defaultSize = u32(file), sampleCount = u32(file);
        require(sampleCount == source.frameCount && stsz.payloadBytes() == 12 + (defaultSize == 0 ? 4 * sampleCount : 0),
                "The video stage lost or added E04 pictures");
        Atom stco = optional(table,STCO), co64 = optional(table,CO64);
        require((stco == null) != (co64 == null), "The AVC sample offsets are missing or ambiguous");
        Atom offsets = stco == null ? co64 : stco;
        long chunks = tableEntries(file,offsets,stco == null ? 8 : 4);
        require(chunks > 0 && chunks <= sampleCount, "Invalid E04 AVC chunk count");
        for (long i = 0; i < chunks; i++) {
            check.run();
            long offset = stco == null ? file.readLong() : u32(file);
            require(offset >= mdat.payload() && offset < mdat.end(), "An AVC chunk is outside the preserved media data");
        }
        Atom ctts = optional(table,CTTS);
        if (ctts != null) {
            long entries = tableEntries(file,ctts,8);
            long count = 0;
            for (long i = 0; i < entries; i++) {
                check.run();
                long n = u32(file);
                require(n > 0 && n <= sampleCount - count && file.readInt() == 0,
                        "E04 sound export needs unreordered AVC frames");
                count += n;
            }
            require(count == sampleCount, "Incomplete E04 composition clock");
        }
        Atom stts = one(table,STTS);
        long runs = tableEntries(file,stts,8);
        long ticks = 0, frames = 0;
        for (long i = 0; i < runs; i++) {
            check.run();
            long count = u32(file), delta = u32(file);
            require(count > 0 && count <= sampleCount - frames && delta > 0, "Invalid AVC presentation intervals");
            for (long n = 0; n < count; n++) {
                require(near(ticks,scale,source.pictures.at(frames)), "AVC changed an authored E04 picture timestamp");
                ticks = Math.addExact(ticks,delta);
                frames++;
            }
        }
        require(frames == sampleCount && ticks == mediaDuration,
                "AVC changed the final E04 picture hold");
    }

    private static byte[] edit(RandomAccessFile file, Atom edts, long oldScale, long authored, Runnable check)
            throws IOException {
        List<Atom> entries = children(file,edts.payload(),edts.end(),check,ELST);
        Atom list = one(entries,ELST);
        file.seek(list.payload());
        int version = fullVersion(file.readInt());
        require(list.payloadBytes() == (version == 1 ? 28 : 20) && u32(file) == 1,
                "The E04 AVC stage has an unsupported edit list");
        long oldTime = clock(file,version);
        long mediaTime = version == 1 ? file.readLong() : file.readInt();
        int rate = file.readInt();
        require(mediaTime >= 0 && rate == 0x00010000 && near(oldTime,oldScale,authored),
                "The AVC stage has shifted or trimmed the E04 timeline");
        return box(EDTS,out -> out.write(box(ELST,entry -> {
            entry.writeInt(1<<24); entry.writeInt(1);
            entry.writeLong(authored); entry.writeLong(mediaTime); entry.writeInt(rate);
        })));
    }

    private static final class Atom {
        final long at, bytes;
        final int header, type;
        Atom(long at, long bytes, int header, int type) {
            this.at=at; this.bytes=bytes; this.header=header; this.type=type;
        }
        long payload() { return at + header; }
        long end() { return at + bytes; }
        long payloadBytes() { return bytes - header; }
    }

    private static Atom atom(RandomAccessFile in, long at, long bound) throws IOException {
        require(at >= 0 && at <= bound - 8, "Incomplete E04 container box");
        in.seek(at);
        long bytes = u32(in);
        int type = in.readInt();
        int header = 8;
        if (bytes == 1) {
            require(at <= bound - 16, "Incomplete E04 extended container box");
            bytes = in.readLong();
            header = 16;
        }
        require(bytes >= header && bytes <= bound - at, "Invalid E04 box extent or open-ended storage");
        return new Atom(at,bytes,header,type);
    }

    private static List<Atom> children(RandomAccessFile in,long start,long end,Runnable check,int... allowed)
            throws IOException {
        List<Atom> atoms = new ArrayList<>();
        long pos = start;
        while (pos < end) {
            check.run();
            Atom atom = atom(in,pos,end);
            boolean supported = allowed.length == 0;
            for (int type : allowed) supported |= type == atom.type;
            require(supported, "Unexpected E04 AVC container box");
            atoms.add(atom); pos = atom.end();
        }
        require(pos == end, "Incomplete E04 container directory");
        return atoms;
    }

    private static Atom optional(List<Atom> atoms,int type) throws IOException {
        Atom match=null;
        for (Atom atom:atoms) if(atom.type==type){
            require(match==null, "Duplicate E04 AVC container box");
            match=atom;
        }
        return match;
    }

    private static Atom one(List<Atom> atoms,int type) throws IOException {
        Atom atom=optional(atoms,type);
        require(atom!=null, "Required E04 AVC container box is missing");
        return atom;
    }

    private static long tableEntries(RandomAccessFile in,Atom row,int stride) throws IOException {
        require(row.payloadBytes() >= 8, "Missing E04 AVC table header");
        in.seek(row.payload());
        require(in.readInt()==0, "Unsupported E04 AVC table format");
        long n=u32(in);
        if(stride>0) require(row.payloadBytes()==8+n*stride, "Invalid E04 AVC table extent");
        return n;
    }

    private static long u32(RandomAccessFile in) throws IOException {
        return Integer.toUnsignedLong(in.readInt());
    }

    private static int fullVersion(int bits) throws IOException {
        int version = bits >>> 24;
        require(version<=1,"Unsupported E04 movie header version");
        return version;
    }

    private static long clock(RandomAccessFile in,int version) throws IOException {
        long value=version==1?in.readLong():u32(in);
        require(value>=0,"E04 movie value exceeds its admitted clock");
        return value;
    }

    private static boolean near(long ticks,long scale,long us) {
        long seconds=ticks/scale;
        if(seconds>Long.MAX_VALUE/MOVIE_SCALE-1)return false;
        long actual=seconds*MOVIE_SCALE+(ticks%scale)*MOVIE_SCALE/scale;
        return Math.abs(actual-us)<=(MOVIE_SCALE+scale-1)/scale+1;
    }

    private static byte[] tail(RandomAccessFile in,Atom box,int bytes) throws IOException {
        require(in.getFilePointer()==box.end()-bytes,"Unexpected E04 movie header fields");
        byte[] out=new byte[bytes]; in.readFully(out); return out;
    }

    private static byte[] quickTime(long oldBrandBytes) throws IOException {
        require(oldBrandBytes<=UINT,"E04 brand box exceeds its format");
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(bytes)){
            boolean extraBrand=oldBrandBytes==24;
            out.writeInt(extraBrand?24:20);out.writeInt(FTYP);out.writeInt(QT);out.writeInt(0);out.writeInt(QT);
            if(extraBrand)out.writeInt(QT);
            if(oldBrandBytes>=28){out.writeInt((int)(oldBrandBytes-20));out.writeInt(FREE);}
        }
        return bytes.toByteArray();
    }

    private static void putWord(byte[] bytes,int start,int value) {
        for(int i=0;i<4;i++)bytes[start+i]=(byte)(value >>> (24-8*i));
    }

    private interface Body { void write(DataOutputStream out) throws IOException; }

    private static byte[] box(int tag,Body body) throws IOException {
        ByteArrayOutputStream contents=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(contents)){body.write(out);}
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(bytes)){
            out.writeInt(contents.size()+8);out.writeInt(tag);contents.writeTo(out);
        }
        return bytes.toByteArray();
    }

    private static long wireLength(long payload) {
        return Math.addExact(payload,payload>UINT-8?16:8);
    }

    private static void writeBoxHeader(RandomAccessFile out,int kind,long payload) throws IOException {
        long size=wireLength(payload);
        out.writeInt(size>UINT?1:(int)size);out.writeInt(kind);
        if(size>UINT)out.writeLong(size);
    }

    private static long replaceLength(long whole,long previous,long next) {
        return Math.addExact(whole-previous,next);
    }

    private static void copy(RandomAccessFile file,Atom box,byte[] buffer,Runnable check) throws IOException {
        long from=box.at, to=file.getFilePointer();
        for(long left=box.bytes;left>0;){
            check.run();
            int bytes=(int)Math.min(left,buffer.length);
            file.seek(from);file.readFully(buffer,0,bytes);
            file.seek(to);file.write(buffer,0,bytes);
            from+=bytes;to+=bytes;left-=bytes;
        }
    }

    private static void require(boolean valid,String message)throws IOException {
        if(!valid)throw new IOException(message);
    }
}
