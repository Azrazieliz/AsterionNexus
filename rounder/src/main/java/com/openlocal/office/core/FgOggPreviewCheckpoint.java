package com.openlocal.office.core;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/** Only a sealed structural page boundary, bound to the exact retained
 * account/path/id/clock/extent/checksum. Neither compressed media nor PCM,
 * metadata text, waveform or audio samples are stored. Caller holds the
 * existing cross-process exact derived generator lane. */
final class FgOggPreviewCheckpoint implements FgCoverFreeOgg.Progress {
    private static final int MAGIC=0x4f475031,VERSION=1;
    private static final int STATE=FgCoverFreeOgg.State.BYTES;
    private static final int BODY=8+32+2*STATE,TOTAL=BODY+32;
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
    FgOggPreviewCheckpoint(File privateRoot,String scope,String path,long id,long size,long modified,String md5)throws IOException{
        if(scope==null||scope.isBlank()||path==null||!path.startsWith("/")||id<=0||size<=0||modified<=0||
            md5==null||!md5.matches("[0-9a-f]{32}"))throw new IOException("Exact Ogg checkpoint revision required");
        this.size=size;
        binding=sha(FgDerivedPreviewCache.identity("nexus-ogg-preview-coverage/1",scope,path,Long.toString(id),
            Long.toString(size),Long.toString(modified),md5).getBytes(StandardCharsets.UTF_8));
        String key=hex(binding);
        File root=privateRoot.getCanonicalFile();
        File folder=new File(root,"nexus-ogg-preview-coverage-v1/"+key.substring(0,2));
        file=new File(folder,key+".proof");
        if(!folder.getCanonicalFile().equals(folder)||!file.getCanonicalFile().equals(file))
            throw new IOException("Invalid private Ogg checkpoint path");
    }
    @Override public FgCoverFreeOgg.State load(FgCoverFreeOgg.State header,long expected)throws IOException{
        if(expected!=size||!file.isFile()||file.length()!=TOTAL)return null;
        byte[] raw=new byte[TOTAL];
        try(DataInputStream in=new DataInputStream(new FileInputStream(file))){
            in.readFully(raw);if(in.read()!=-1)return null;
        }
        byte[] body=Arrays.copyOf(raw,BODY);
        if(!MessageDigest.isEqual(sha(body),Arrays.copyOfRange(raw,BODY,TOTAL)))return null;
        ByteBuffer b=ByteBuffer.wrap(body);
        if(b.getInt()!=MAGIC||b.getInt()!=VERSION)return null;
        byte[] key=new byte[32],anchor=new byte[STATE],state=new byte[STATE];
        b.get(key);b.get(anchor);b.get(state);
        if(!MessageDigest.isEqual(key,binding)||!Arrays.equals(anchor,header.encode()))return null;
        try{
            FgCoverFreeOgg.State restored=FgCoverFreeOgg.State.decode(state);
            return restored.extendsHeader(header,size)?restored:null;
        }catch(IOException invalid){return null;}
    }
    @Override public void save(FgCoverFreeOgg.State header,FgCoverFreeOgg.State current)throws IOException{
        if(!current.extendsHeader(header,size))throw new IOException("Invalid Ogg structural checkpoint");
        byte[] data=ByteBuffer.allocate(BODY).putInt(MAGIC).putInt(VERSION).put(binding)
            .put(header.encode()).put(current.encode()).array();
        File dir=file.getParentFile();
        if(dir==null||!dir.getCanonicalFile().equals(dir)||!dir.isDirectory()&&!dir.mkdirs()&&!dir.isDirectory()||
            !file.getCanonicalFile().equals(file))throw new IOException("Private Ogg progress directory unavailable");
        File pending=new File(dir,file.getName()+".new");
        if(!pending.getCanonicalFile().equals(pending))throw new IOException("Invalid Ogg checkpoint stage");
        try{
            try(FileOutputStream out=new FileOutputStream(pending)){
                out.write(data);out.write(sha(data));out.getFD().sync();
            }
            Files.move(pending.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{if(pending.exists())pending.delete();}
    }
    @Override public void forget()throws IOException{
        if(file.exists()&&!file.delete())throw new IOException("Ogg derived checkpoint could not be removed");
    }
}
