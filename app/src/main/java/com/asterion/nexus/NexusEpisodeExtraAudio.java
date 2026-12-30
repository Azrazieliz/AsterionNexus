package com.asterion.nexus;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.*;

/** Independently verified auxiliary AAC track payloads and all presentation
 * timestamps. Disk-backed timing witnesses scale with actual packet count. */
final class NexusEpisodeExtraAudio implements Closeable {
    private static final String METHOD="all-extra-audio-payload-pts/1";
    final List<String> languages;
    final int[] output;
    private final DataOutputStream[] writes;
    private final DataInputStream[] reads;
    private final File[] files;
    private final MessageDigest[] expected,actual;
    private final long[] counts,compared,maximum;
    private boolean readback;
    NexusEpisodeExtraAudio(File dir,String project,List<String> languages,int[] output)throws Exception{
        this.languages=List.copyOf(languages);this.output=output.clone();
        int n=languages.size();
        files=new File[n];writes=new DataOutputStream[n];reads=new DataInputStream[n];
        counts=new long[n];compared=new long[n];maximum=new long[n];
        expected=new MessageDigest[n];actual=new MessageDigest[n];
        try{
            for(int i=0;i<n;i++){
                expected[i]=MessageDigest.getInstance("SHA-256");actual[i]=MessageDigest.getInstance("SHA-256");
                files[i]=File.createTempFile(project+".aux-clock-", ".tmp",dir);
                writes[i]=new DataOutputStream(new BufferedOutputStream(new FileOutputStream(files[i])));
            }
        }catch(Exception e){try{close();}catch(IOException suppressed){e.addSuppressed(suppressed);}throw e;}
    }
    boolean reading(){return readback;}
    long count(int track){return readback?compared[track]:counts[track];}
    void sample(int track,ByteBuffer sample,int size,long pts,boolean sync)throws IOException{
        if(pts<0||size<=0)throw new IOException("Invalid auxiliary audio packet");
        MessageDigest hash=readback?actual[track]:expected[track];
        hash.update((byte)(size>>>24));hash.update((byte)(size>>>16));hash.update((byte)(size>>>8));hash.update((byte)size);
        ByteBuffer copy=sample.duplicate();copy.position(0);copy.limit(size);hash.update(copy);
        if(!readback){writes[track].writeLong(pts);writes[track].writeBoolean(sync);counts[track]++;}
        else{
            if(compared[track]>=counts[track])throw new IOException("Unexpected auxiliary audio packet");
            long prior=reads[track].readLong();boolean flag=reads[track].readBoolean();
            long difference=Math.abs(Math.subtractExact(prior,pts));
            if(difference>1000L||flag!=sync)throw new IOException("Auxiliary audio packet timing differs");
            compared[track]++;maximum[track]=Math.max(maximum[track],difference);
        }
    }
    void rewind()throws IOException{
        for(int i=0;i<files.length;i++){
            writes[i].close();writes[i]=null;
            if(files[i].length()!=Math.multiplyExact(counts[i],9L))throw new IOException("Incomplete auxiliary clock witness");
            reads[i]=new DataInputStream(new BufferedInputStream(new FileInputStream(files[i])));
        }
        readback=true;
    }
    JSONObject complete()throws Exception{
        JSONArray tracks=new JSONArray();
        for(int i=0;i<files.length;i++){
            byte[] original=expected[i].digest();
            if(compared[i]!=counts[i]||counts[i]<=0||reads[i].read()!=-1||!MessageDigest.isEqual(original,actual[i].digest()))
                throw new IOException("Auxiliary audio payload readback differs from originals");
            StringBuilder hex=new StringBuilder();for(byte b:original)hex.append(String.format(Locale.ROOT,"%02x",b&255));
            tracks.put(new JSONObject().put("language",languages.get(i)).put("packets",counts[i])
                .put("max_pts_delta_us",maximum[i]).put("packet_sha256",hex.toString()));
        }
        return new JSONObject().put("method",METHOD).put("tracks",tracks);
    }
    @Override public void close()throws IOException{
        IOException error=null;
        for(int i=0;i<files.length;i++){
            try{if(writes[i]!=null)writes[i].close();}catch(IOException e){error=e;}
            try{if(reads[i]!=null)reads[i].close();}catch(IOException e){if(error==null)error=e;else error.addSuppressed(e);}
            if(files[i]!=null&&files[i].exists()&&!files[i].delete()){
                IOException e=new IOException("Cannot release auxiliary audio clock witness");if(error==null)error=e;else error.addSuppressed(e);
            }
        }
        if(error!=null)throw error;
    }
}
