package com.openlocal.office.core;

import java.io.*;
import java.util.*;
import java.util.zip.*;

/** Shared inherited Office/Notes container. All unchanged member bytes are
 * verified during save; duplicate or ambiguous paths are never overwritten. */
final class ZipPackage {
    private static final long DEFAULT_MAX_UNCOMPRESSED_BYTES=96L*1024*1024;
    private static final int MAX_ENTRIES=10000;
    final LinkedHashMap<String,byte[]> entries;
    private final LinkedHashMap<String,ZipEntry> metadata;
    private ZipPackage(LinkedHashMap<String,byte[]> entries,LinkedHashMap<String,ZipEntry> metadata){
        this.entries=entries;this.metadata=metadata;
    }
    static ZipPackage read(byte[] bytes)throws IOException{return read(bytes,DEFAULT_MAX_UNCOMPRESSED_BYTES);}
    static ZipPackage read(byte[] bytes,long maxUncompressedBytes)throws IOException{
        if(maxUncompressedBytes<1)throw new IllegalArgumentException("Invalid package limit");
        LinkedHashMap<String,byte[]> map=new LinkedHashMap<>();
        LinkedHashMap<String,ZipEntry> info=new LinkedHashMap<>();
        long total=0;
        try(ZipInputStream input=new ZipInputStream(new ByteArrayInputStream(bytes))){
            byte[] buffer=new byte[64*1024];
            for(ZipEntry e;(e=input.getNextEntry())!=null;){
                interrupt();String name=e.getName();validateName(name);
                if(info.size()>=MAX_ENTRIES||info.containsKey(name))
                    throw new IOException("Office package contains duplicate or excessive entries");
                info.put(name,new ZipEntry(e));
                ByteArrayOutputStream part=new ByteArrayOutputStream();
                for(int n;(n=input.read(buffer))!=-1;){
                    interrupt();if(n>maxUncompressedBytes-total)throw new IOException("Office package exceeds safe decompression limit");
                    total+=n;part.write(buffer,0,n);
                }
                input.closeEntry();
                if(e.isDirectory()){
                    if(part.size()!=0)throw new IOException("Office directory entry contains bytes");
                }else map.put(name,part.toByteArray());
            }
        }
        if(map.isEmpty())throw new IOException("Not an Office/ZIP package");
        return new ZipPackage(map,info);
    }
    private static void validateName(String name)throws IOException{
        if(name.isEmpty()||name.length()>4096||name.startsWith("/")||name.indexOf('\\')>=0||
           name.indexOf('\0')>=0||name.indexOf(':')>=0)throw new IOException("Invalid Office package path");
        String plain=name.endsWith("/")?name.substring(0,name.length()-1):name;
        for(String part:plain.split("/",-1))if(part.isEmpty()||part.equals(".")||part.equals(".."))
            throw new IOException("Ambiguous Office package path");
    }
    boolean editable(){
        return entries.keySet().stream().map(n->n.toLowerCase(Locale.ROOT))
            .noneMatch(n->n.startsWith("_xmlsignatures/")||n.endsWith("vbaproject.bin"));
    }
    void requireEditable(){if(!editable())throw new IllegalArgumentException("Signed or macro-enabled package cannot be edited without invalidating its authority");}
    byte[] get(String name)throws IOException{
        byte[] bytes=entries.get(name);if(bytes==null)throw new IOException("Missing package entry: "+name);return bytes;
    }
    byte[] write()throws IOException{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(ZipOutputStream output=new ZipOutputStream(bytes)){
            LinkedHashSet<String> order=new LinkedHashSet<>(metadata.keySet());order.addAll(entries.keySet());
            for(String name:order){
                interrupt();validateName(name);
                ZipEntry previous=metadata.get(name);
                boolean dir=previous!=null&&previous.isDirectory();
                byte[] content=dir?new byte[0]:entries.get(name);
                if(content==null)continue; // intentionally removed member
                ZipEntry e=new ZipEntry(name);
                if(previous!=null){
                    if(previous.getTime()>=0)e.setTime(previous.getTime());
                    if(previous.getComment()!=null)e.setComment(previous.getComment());
                    if(previous.getMethod()==ZipEntry.STORED){
                        CRC32 crc=new CRC32();crc.update(content);e.setMethod(ZipEntry.STORED);
                        e.setSize(content.length);e.setCompressedSize(content.length);e.setCrc(crc.getValue());
                    }
                }
                output.putNextEntry(e);output.write(content);output.closeEntry();
            }
        }
        byte[] result=bytes.toByteArray();verify(result);return result;
    }
    private void verify(byte[] archive)throws IOException{
        Set<String> seen=new HashSet<>();
        try(ZipInputStream input=new ZipInputStream(new ByteArrayInputStream(archive))){
            byte[] buffer=new byte[64*1024];
            for(ZipEntry e;(e=input.getNextEntry())!=null;){
                interrupt();if(e.isDirectory())continue;
                byte[] expected=entries.get(e.getName());
                if(expected==null||!seen.add(e.getName()))throw new IOException("Office save member mismatch");
                int at=0;
                for(int n;(n=input.read(buffer))!=-1;){
                    interrupt();
                    if(n>expected.length-at)throw new IOException("Office save member size differs");
                    for(int i=0;i<n;i++)if(buffer[i]!=expected[at+i])throw new IOException("Office save member bytes differ");
                    at+=n;
                }
                if(at!=expected.length)throw new IOException("Office save member truncated");
                input.closeEntry();
            }
        }
        if(!seen.equals(entries.keySet()))throw new IOException("Office save lost package members");
    }
    private static void interrupt()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Office operation cancelled");
    }
}
