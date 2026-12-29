package com.openlocal.office.core;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.File;
import java.nio.file.Files;

public class FgDerivedPreviewRetentionTest {
    private static File entry(File directory,char id,long expiry,long touched,int size)throws Exception{
        directory.mkdirs();
        File file=new File(directory,String.valueOf(id).repeat(64)+"."+expiry+"."+ "f".repeat(64)+".webp");
        Files.write(file.toPath(),new byte[size]);
        assertTrue(file.setLastModified(touched));
        return file;
    }
    @Test public void retainsWarmDurableEntriesAndEvictsOnlyDerivedPayloads()throws Exception{
        File root=Files.createTempDirectory("preview-budget").toFile();
        long now=System.currentTimeMillis();
        File cold=entry(new File(root,"webp-aa"),'a',0,now-30000,20);
        File warm=entry(new File(root,"webp-bb"),'b',0,now-10000,20);
        File recent=entry(new File(root,"webp-cc"),'c',0,now,20);
        File temporary=entry(new File(root,"temporary"),'d',now+60000,now,20);
        File original=new File(root,"source-original.mp4");Files.write(original.toPath(),new byte[200]);
        File staging=new File(root,"unfinished-download.part");Files.write(staging.toPath(),new byte[20]);
        assertEquals(1,FgDerivedPreviewRetention.prune(root,recent,40,now));
        assertTrue(cold.exists());assertFalse(temporary.exists());
        assertTrue(warm.exists());assertTrue(recent.exists());assertTrue(original.exists());assertTrue(staging.exists());
    }
    @Test public void noAgeExpirationForDurableAndNeverEvictKeep()throws Exception{
        File root=Files.createTempDirectory("preview-warm").toFile();
        long now=System.currentTimeMillis();
        File old=entry(new File(root,"webp-aa"),'a',0,now-100000,20);
        File expired=entry(new File(root,"temporary"),'b',now-1,now,20);
        assertEquals(1,FgDerivedPreviewRetention.prune(root,old,40,now));
        assertTrue(old.exists());assertFalse(expired.exists());
        assertEquals(0,FgDerivedPreviewRetention.prune(root,old,0,now));
        assertTrue(old.exists());
    }
    @Test public void visibleMemoryEntryOutranksOldDiskTimestamp()throws Exception{
        File root=Files.createTempDirectory("preview-memory-recency").toFile();
        long now=System.currentTimeMillis();
        File visible=entry(new File(root,"temporary"),'a',now+60000,now-30000,20);
        File old=entry(new File(root,"temporary"),'b',now+60000,now-10000,20);
        assertEquals(1,FgDerivedPreviewRetention.prune(root,null,20,now,
            file->file.equals(visible)?now:file.lastModified()));
        assertTrue(visible.exists());assertFalse(old.exists());
    }

}
