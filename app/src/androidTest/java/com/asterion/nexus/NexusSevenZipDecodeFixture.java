package com.asterion.nexus;

import android.content.Context;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import me.zhanghai.android.libarchive.Archive;
import me.zhanghai.android.libarchive.ArchiveEntry;

/** Later-only Android integration fixture. Synthetic member bytes, no
 * account, cloud request, downloaded corpus, or original file access. */
public final class NexusSevenZipDecodeFixture {
    private static void check(boolean ok,String error){if(!ok)throw new AssertionError(error);}
    public static void verify(Context context)throws Exception{
        File root=Files.createTempDirectory(context.getCacheDir().toPath(),"nexus-seven-fixture").toFile();
        File incoming=new File(root,"example.7z");
        byte[] content="exact local check".getBytes(StandardCharsets.UTF_8);
        long writer=Archive.writeNew();
        try{
            Archive.writeSetFormat7zip(writer);
            Archive.writeOpenFileName(writer,incoming.getAbsolutePath().getBytes(StandardCharsets.UTF_8));
            long row=ArchiveEntry.new1();
            try{
                ArchiveEntry.setPathnameUtf8(row,"chapter/entry.txt");
                ArchiveEntry.setFiletype(row,ArchiveEntry.AE_IFREG);
                ArchiveEntry.setSize(row,content.length);
                Archive.writeHeader(writer,row);
                ByteBuffer buffer=ByteBuffer.allocateDirect(content.length);
                buffer.put(content).flip();
                Archive.writeData(writer,buffer);
                Archive.writeFinishEntry(writer);
            }finally{ArchiveEntry.free(row);}
            Archive.writeClose(writer);
        }finally{Archive.free(writer);}
        try{
            try(NexusArchiveSession session=NexusArchiveSession.open(incoming,()->false)){
                check("7z".equals(session.plan.format),"7z did not use the native archive session");
                check(session.plan.files.size()==1&&session.plan.directories.contains("chapter"),"7z exact inventory missing");
                var selected=session.plan.files.get(0);
                check("chapter/entry.txt".equals(selected.path)&&selected.length==content.length,"7z member identity changed");
                var proof=session.stageOne(selected,root,()->false);
                try{check(Arrays.equals(content,Files.readAllBytes(proof.file.toPath())),"7z member readback differed");}
                finally{proof.file.delete();}
            }
        }finally{
            incoming.delete();
            root.delete();
        }
    }
}
