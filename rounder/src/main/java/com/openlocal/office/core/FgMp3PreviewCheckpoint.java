package com.openlocal.office.core;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/** Exact, sealed MP3 structural frame-boundary progress. No media bytes,
 * ID3 text, acoustic features, or PCM are retained. The caller holds the
 * existing cross-process exact derived generator lane and re-observes
 * the original revision before and after the preview computation. */
final class FgMp3PreviewCheckpoint implements FgCoverFreeMp3.Progress{
    private static final int MAGIC=0x4d503350,VERSION=1;
    private static final int ANCHOR=FgCoverFreeMp3.Roster.ANCHOR_BYTES;
    private static final int BODY=8+32+ANCHOR+8,TOTAL=BODY+32;
    private final byte[] binding;
    private final long size;
    private final File file;
    private static byte[] sha(byte[] b){
        try{return MessageDigest.getInstance("SHA-256").digest(b);}
        catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    private static String hex(byte[] b){
        StringBuilder s=new StringBuilder(b.length*2);
        for(byte v:b)s.append(Character.forDigit((v&255)>>>4,16)).append(Character.forDigit(v&15,16));
        return s.toString();
    }
    FgMp3PreviewCheckpoint(File privateRoot,String scope,String path,long id,long size,long modified,String md5)throws IOException{
        if(scope==null||scope.isBlank()||path==null||!path.startsWith("/")||id<=0||size<=0||modified<=0||
            md5==null||!md5.matches("[0-9a-f]{32}"))throw new IOException("Exact MP3 checkpoint revision required");
        this.size=size;
        binding=sha(FgDerivedPreviewCache.identity("nexus-mp3-preview-coverage/1",scope,path,Long.toString(id),
            Long.toString(size),Long.toString(modified),md5).getBytes(StandardCharsets.UTF_8));
        String key=hex(binding);
        File root=privateRoot.getCanonicalFile();
        File dir=new File(root,"nexus-mp3-preview-coverage-v1/"+key.substring(0,2));
        file=new File(dir,key+".proof");
        if(!dir.getCanonicalFile().equals(dir)||!file.getCanonicalFile().equals(file))
            throw new IOException("Invalid private MP3 checkpoint path");
    }
    @Override public long load(FgCoverFreeMp3.Roster roster,long expected)throws IOException{
        if(expected!=size||!file.isFile()||file.length()!=TOTAL)return -1L;
        byte[] raw=new byte[TOTAL];
        try(DataInputStream in=new DataInputStream(new FileInputStream(file))){
            in.readFully(raw);if(in.read()!=-1)return -1L;
        }
        byte[] body=Arrays.copyOf(raw,BODY);
        if(!MessageDigest.isEqual(sha(body),Arrays.copyOfRange(raw,BODY,TOTAL)))return -1L;
        ByteBuffer b=ByteBuffer.wrap(body);
        if(b.getInt()!=MAGIC||b.getInt()!=VERSION)return -1L;
        byte[] key=new byte[32],anchor=new byte[ANCHOR];
        b.get(key);b.get(anchor);
        long next=b.getLong();
        return MessageDigest.isEqual(key,binding)&&Arrays.equals(anchor,roster.anchor())&&
            roster.validPosition(size,next)?next:-1L;
    }
    @Override public void save(FgCoverFreeMp3.Roster roster,long expected,long next)throws IOException{
        if(expected!=size||!roster.validPosition(size,next))throw new IOException("Invalid MP3 structural checkpoint");
        byte[] data=ByteBuffer.allocate(BODY).putInt(MAGIC).putInt(VERSION).put(binding)
            .put(roster.anchor()).putLong(next).array();
        File dir=file.getParentFile();
        if(dir==null||!dir.getCanonicalFile().equals(dir)||!dir.isDirectory()&&!dir.mkdirs()&&!dir.isDirectory()||
            !file.getCanonicalFile().equals(file))throw new IOException("Private MP3 progress directory unavailable");
        File pending=new File(dir,file.getName()+".new");
        if(!pending.getCanonicalFile().equals(pending))throw new IOException("Invalid MP3 checkpoint stage");
        try{
            try(FileOutputStream out=new FileOutputStream(pending)){
                out.write(data);out.write(sha(data));out.getFD().sync();
            }
            Files.move(pending.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{if(pending.exists())pending.delete();}
    }
    @Override public void forget()throws IOException{
        if(file.exists()&&!file.delete())throw new IOException("MP3 structural checkpoint cleanup unavailable");
    }
}
