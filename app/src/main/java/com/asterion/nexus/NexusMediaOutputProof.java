package com.asterion.nexus;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.security.MessageDigest;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;

/** Exact completed output bytes, separate from media/packet validation.
 * A receipt is not a claim that a codec completed or that a file is published. */
final class NexusMediaOutputProof {
    record Proof(String sha256,long bytes){
        Proof{
            if(sha256==null||!sha256.matches("[0-9a-f]{64}")||bytes<=0)
                throw new IllegalArgumentException("Invalid media output proof");
        }
    }
    private NexusMediaOutputProof(){}
    static Proof capture(File file,BooleanSupplier stop)throws IOException{
        if(!Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS)||!file.equals(file.getCanonicalFile()))
            throw new IOException("Completed media file is unavailable");
        long length=file.length(),modified=file.lastModified(),read=0;
        if(length<=0)throw new IOException("Empty media output");
        MessageDigest sha;
        try{sha=MessageDigest.getInstance("SHA-256");}
        catch(java.security.NoSuchAlgorithmException e){throw new AssertionError(e);}
        try(FileInputStream in=new FileInputStream(file)){
            byte[] buffer=new byte[256*1024];
            for(;;){
                if(stop.getAsBoolean()||Thread.currentThread().isInterrupted())
                    throw new InterruptedIOException("Output verification cancelled");
                int n=in.read(buffer);if(n<0)break;
                if(n<=0||n>length-read)throw new IOException("Output extent changed");
                read+=n;sha.update(buffer,0,n);
            }
        }
        if(read!=length||file.length()!=length||file.lastModified()!=modified)
            throw new IOException("Output changed during complete readback");
        StringBuilder digest=new StringBuilder(64);
        for(byte b:sha.digest())digest.append(String.format(java.util.Locale.ROOT,"%02x",b&255));
        return new Proof(digest.toString(),length);
    }
    static void requireExact(File file,Proof proof,BooleanSupplier stop)throws IOException{
        if(!capture(file,stop).equals(proof))throw new IOException("Retained media bytes changed; original proof not satisfied");
    }
    static JSONObject bind(JSONObject row,Proof proof)throws org.json.JSONException{
        return row.put("output_proof","complete-sha256/1").put("output_sha256",proof.sha256())
            .put("output_bytes",proof.bytes());
    }
    static Proof read(JSONObject row)throws org.json.JSONException{
        if(!"complete-sha256/1".equals(row.optString("output_proof")))
            throw new IllegalArgumentException("No exact completed media byte proof");
        return new Proof(row.getString("output_sha256"),row.getLong("output_bytes"));
    }
}
