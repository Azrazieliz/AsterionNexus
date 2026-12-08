package com.openlocal.office.core;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Only verified-format derived cache records are disposable. The caller
 * holds the cache shard lock. No original, pin, transfer or unrelated file
 * is ever a candidate. Durable representations have no age expiration. */
public final class FgDerivedPreviewRetention {
    private FgDerivedPreviewRetention(){}
    private static final long MIB=1024L*1024L;
    /** Auto capacity grows with actual internal storage, not a 512 MiB
     * historical default. It is a ceiling, not a preallocation. */
    public static long capacityBytes(long totalBytes,int configuredMib){
        if(totalBytes<=0)totalBytes=8L*1024*MIB;
        long automatic=Math.max(256*MIB,totalBytes/8);
        long configured=configuredMib>0?(long)configuredMib*MIB:automatic;
        return Math.max(128*MIB,Math.min(configured,totalBytes/3));
    }
    public static long freeReserve(long totalBytes){
        return Math.max(512*MIB,Math.min(4L*1024*MIB,totalBytes/40));
    }
    private static boolean payload(File file){
        return file.isFile()&&file.getName().matches("[a-f0-9]{64}\\.[0-9]+\\.[a-f0-9]{64}\\.(?:webp|preview)");
    }
    private static long expiration(File file){
        try{return Long.parseLong(file.getName().split("\\.")[1]);}
        catch(RuntimeException invalid){return -1L;}
    }
    private static void collect(File dir,List<File> result){
        File[] entries=dir.listFiles();
        if(entries==null)return;
        for(File entry:entries){
            if(payload(entry))result.add(entry);
            else if(entry.isDirectory()&&(entry.getName().matches("webp-[a-f0-9]{2}")||entry.getName().equals("temporary"))){
                File[] children=entry.listFiles();
                if(children!=null)for(File child:children)if(payload(child))result.add(child);
            }
        }
    }
    /** Used once for legacy cache admission and after reclamation, never
     * per normal preview write. All payload accounting excludes originals. */
    public static long bytes(File shard){
        List<File> files=new ArrayList<>();collect(shard,files);
        long total=0L;
        for(File f:files)total=Math.addExact(total,f.length());
        return total;
    }
    public static long reclamationTarget(long budget,long incoming){
        if(budget<=0)return 0;
        return Math.max(0L,Math.min(budget-incoming,budget-budget/10));
    }
    /** Reclaim expired and then least-recently-used derived representations.
     * Always retain the just-committed/actively returned entry. Count actual
     * successful removals, not desired reclamation. */
    public static int prune(File shard,File keep,long maxBytes,long now){
        return prune(shard,keep,maxBytes,now,File::lastModified);
    }
    public static int prune(File shard,File keep,long maxBytes,long now,java.util.function.ToLongFunction<File> accessed){
        List<File> files=new ArrayList<>();collect(shard,files);
        int evicted=0;
        long used=0L;
        List<File> candidates=new ArrayList<>();
        for(File file:files){
            long expires=expiration(file);
            if(!file.equals(keep)&&expires>0&&expires<=now&&file.delete()){
                evicted++;continue;
            }
            used+=file.length();
            if(!file.equals(keep))candidates.add(file);
        }
        // Unverified/temporary previews are evicted before durable ones.
        // Within each quality class retain the most recently used records.
        candidates.sort(Comparator.comparingInt((File f)->expiration(f)>0?0:1)
            .thenComparingLong(accessed).thenComparing(File::getAbsolutePath));
        for(File file:candidates){
            if(used<=Math.max(0L,maxBytes))break;
            long bytes=file.length();
            if(file.delete()){used-=bytes;evicted++;}
        }
        return evicted;
    }
}
