package com.asterion.nexus;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.*;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;

/** Private, read-only native viewer lease. The selected member is verified
 * through its actual ZIP stream before publication; no Gallery item or device
 * destination is created. All temporary bytes belong to a scratch lease. */
public final class NexusArchiveMemberProvider extends ContentProvider {
    private record Stage(NexusSpreadsheetStream.Scratch scratch,File file,String name,String mime,long bytes){}
    private static final ConcurrentHashMap<String,Stage> stages=new ConcurrentHashMap<>();
    private static String authority(Context c){return c.getPackageName()+".nexus-archive-member";}
    public static boolean owns(Context c,Uri uri){return uri!=null&&"content".equals(uri.getScheme())&&authority(c).equals(uri.getAuthority());}
    static String witness(long ordinal,ZipEntry e){
        if(e==null||e.isDirectory()||e.getSize()<0||e.getCrc()<0||ordinal<1)return null;
        return NexusOriginalStore.sourceKey("nexus-archive-native-member/1:"+ordinal+":"+e.getName().length()+":"+e.getName()+":"+e.getSize()+":"+e.getCrc());
    }
    static Uri stage(Context c,NexusZipBrowser archive,long ordinal,ZipEntry entry,String mime)throws Exception{
        String expected=witness(ordinal,entry);
        if(expected==null)throw new IOException("Archive member is not verifiable");
        NexusSpreadsheetStream.Scratch scratch=new NexusSpreadsheetStream.Scratch(c,"archive-native-viewer");
        boolean published=false;
        try{
            NexusSpreadsheetStream.available(scratch.directory);
            long free=scratch.directory.getUsableSpace(),reserve=Math.max(64L<<20,free/20);
            if(entry.getSize()>free-reserve)throw new IOException("Not enough temporary phone space to open this member");
            File target=new File(scratch.directory,"member");long total=0;
            try(InputStream in=archive.verifiedStream(ordinal,expected);FileOutputStream out=new FileOutputStream(target)){
                byte[] buffer=new byte[128*1024];
                for(int n;(n=in.read(buffer))!=-1;){
                    NexusSpreadsheetStream.active();
                    total=Math.addExact(total,n);
                    if(total>entry.getSize())throw new IOException("Archive member extent changed");
                    out.write(buffer,0,n);
                    if((total>>>20)!=((total-n)>>>20))NexusSpreadsheetStream.available(scratch.directory);
                }
                out.getFD().sync();
            }
            if(total!=entry.getSize()||!expected.equals(witness(ordinal,archive.entry(ordinal))))
                throw new IOException("Archive member changed");
            String id=UUID.randomUUID().toString();
            String name=entry.getName().substring(entry.getName().lastIndexOf('/')+1);
            stages.put(id,new Stage(scratch,target,name,mime,total));published=true;
            return new Uri.Builder().scheme("content").authority(authority(c)).appendPath(id).appendPath(name).build();
        }finally{if(!published)scratch.close();}
    }
    static void release(Context c,Uri uri){
        if(!owns(c,uri)||uri.getPathSegments().size()!=2)return;
        Stage s=stages.remove(uri.getPathSegments().get(0));
        if(s!=null)try{s.scratch.close();}catch(IOException ignored){}
    }
    private Stage selected(Uri uri)throws FileNotFoundException{
        if(!owns(getContext(),uri)||uri.getPathSegments().size()!=2)throw new FileNotFoundException("Invalid temporary member");
        Stage s=stages.get(uri.getPathSegments().get(0));
        if(s==null||!s.name.equals(uri.getPathSegments().get(1))||!s.file.isFile()||s.file.length()!=s.bytes)
            throw new FileNotFoundException("Member lease expired. Reopen the archive.");
        return s;
    }
    @Override public boolean onCreate(){
        Context app=getContext().getApplicationContext();
        new Thread(()->NexusSpreadsheetStream.recoverScratch(app,"archive-native-viewer"),"nexus-archive-scratch-recovery").start();
        return true;
    }
    @Override public String getType(Uri uri){try{return selected(uri).mime;}catch(FileNotFoundException e){return null;}}
    @Override public Cursor query(Uri uri,String[] projection,String selection,String[] args,String sort){
        String[] columns=projection==null?new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE,"last_modified","mime_type"}:projection;
        MatrixCursor cursor=new MatrixCursor(columns);
        try{
            Stage s=selected(uri);Object[] row=new Object[columns.length];
            for(int i=0;i<columns.length;i++)row[i]=switch(columns[i]){
                case OpenableColumns.DISPLAY_NAME->s.name;case OpenableColumns.SIZE->s.bytes;
                case "last_modified"->s.file.lastModified();case "mime_type"->s.mime;default->null;
            };
            cursor.addRow(row);
        }catch(FileNotFoundException ignored){}
        return cursor;
    }
    @Override public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
        if(!"r".equals(mode))throw new FileNotFoundException("Archive members are read-only");
        return ParcelFileDescriptor.open(selected(uri).file,ParcelFileDescriptor.MODE_READ_ONLY);
    }
    @Override public Uri insert(Uri uri,ContentValues value){throw new UnsupportedOperationException("Read-only archive member");}
    @Override public int update(Uri uri,ContentValues value,String where,String[] args){throw new UnsupportedOperationException("Read-only archive member");}
    @Override public int delete(Uri uri,String where,String[] args){throw new UnsupportedOperationException("Read-only archive member");}
}
