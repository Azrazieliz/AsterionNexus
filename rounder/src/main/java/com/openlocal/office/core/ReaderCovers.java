package com.openlocal.office.core;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.pdf.PdfRenderer;
import android.system.Os;
import android.system.OsConstants;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.Semaphore;

/** Bounded, disk-cached cover extraction. Large cloud ZIPs never get
 * downloaded just to populate an attractive bookshelf.
 */
public final class ReaderCovers {
    private static final Semaphore WORKERS=new Semaphore(2);
    private ReaderCovers(){}
    /** A remote archive cover must never force a complete cloud transfer
     * while building a listing. Preserve covers already in the local cache. */
    public static boolean isExpensiveCloudCover(Uri uri,String name){
        if(uri==null||name==null)return false;
        return FgTeraboxDocumentsProvider.AUTHORITY.equals(uri.getAuthority()) &&
            (isArchive(name)||"folder-cover.jpg".equals(name));
    }
    public static boolean hasCached(Context ctx,Uri uri,long size,long modified){
        if(uri==null)return false;
        File file=new File(new File(ctx.getFilesDir(),"covers-v3"),
            hash(uri.toString()+"|"+size+"|"+modified)+".jpg");
        return file.isFile()&&file.length()>0;
    }
    public static InputStream open(Context ctx,Uri source,String name,
                                   long size,long lastModified) throws IOException {
        File dir=new File(ctx.getFilesDir(),"covers-v3");
        if(!dir.exists()&&!dir.mkdirs())throw new IOException("Cover cache unavailable");
        String key=hash(source.toString()+"|"+size+"|"+lastModified);
        File cached=new File(dir,key+".jpg");
        if(cached.exists()&&cached.length()>0){
            cached.setLastModified(System.currentTimeMillis());
            return new FileInputStream(cached);
        }
        boolean acquired=false;
        try {
            WORKERS.acquire();
            acquired=true;
            if(cached.exists()&&cached.length()>0){
            cached.setLastModified(System.currentTimeMillis());
            return new FileInputStream(cached);
        }
            // For pipe-only TeraBox streams, extracting a thumbnail from a
            // 2GiB remote ZIP would copy the *entire* file. Skip it instead.
            if(isArchive(name)&&size>64L*1024*1024&&
               !isExpensiveCloudCover(source,name)&&!seekable(ctx,source))
                throw new IOException("Cloud archive needs a local/seekable copy before cover preview");
            Bitmap bitmap=isExpensiveCloudCover(source,name)&&isArchive(name)?
                decodeCloudArchiveCover(ctx,source,size):decode(ctx,source,name);
            if(bitmap==null)throw new IOException("No supported illustration/cover");
            File temp=new File(dir,key+".tmp");
            try(FileOutputStream out=new FileOutputStream(temp)){
                if(!bitmap.compress(Bitmap.CompressFormat.JPEG,84,out))
                    throw new IOException("Cannot encode thumbnail");
            }finally{bitmap.recycle();}
            if(!temp.renameTo(cached)){
                if(!cached.exists())throw new IOException("Unable to write cover cache");
                temp.delete();
            }
            if((coverWrites.incrementAndGet()&127)==0)prunePersistentCovers(dir);
            return new FileInputStream(cached);
        }catch(InterruptedException error){
            Thread.currentThread().interrupt();
            throw new IOException("Cover loading interrupted",error);
        }finally {
            if(acquired)WORKERS.release();
        }
    }
    private static final java.util.concurrent.atomic.AtomicInteger coverWrites=
        new java.util.concurrent.atomic.AtomicInteger();
    private static void prunePersistentCovers(File folder){
        File[] entries=folder.listFiles((dir,name)->name.endsWith(".jpg"));
        if(entries==null||entries.length<32)return;
        Arrays.sort(entries,Comparator.comparingLong(File::lastModified).reversed());
        long total=0;
        for(int i=0;i<entries.length;i++){
            total+=entries[i].length();
            if(i>=1000||total>180L*1024*1024)entries[i].delete();
        }
    }
    private static boolean isArchive(String filename){
        String s=filename.toLowerCase(Locale.ROOT);
        return s.endsWith(".zip")||s.endsWith(".cbz")||s.endsWith(".epub");
    }
    private static boolean seekable(Context ctx,Uri uri){
        try(ParcelFileDescriptor fd=ctx.getContentResolver().openFileDescriptor(uri,"r")){
            if(fd==null)return false;
            Os.lseek(fd.getFileDescriptor(),0,OsConstants.SEEK_CUR);
            return true;
        }catch(Exception e){return false;}
    }
    /** Read a cloud ZIP through the existing random-access provider.
     * A cover can be anywhere in a ZIP or ZIP64, including a nested image
     * directory. No whole-book spool is created for browsing. */
    private static Bitmap decodeSeekableCover(Context ctx,Uri uri,long size)throws IOException{
        final long memberBudget=24L*1024*1024;
        try(ParcelFileDescriptor descriptor=ctx.getContentResolver().openFileDescriptor(uri,"r")){
            if(descriptor==null)return null;
            try(SeekableZip zip=new SeekableZip(descriptor,30000,12L*1024*1024)){
                if(size>=0&&zip.size()!=size)throw new IOException("Cloud archive length changed");
                java.util.ArrayList<java.util.zip.ZipEntry> images=new java.util.ArrayList<>();
                java.util.Enumeration<? extends java.util.zip.ZipEntry> all=zip.entries();
                while(all.hasMoreElements()){
                    java.util.zip.ZipEntry entry=all.nextElement();
                    if(!entry.isDirectory()&&rasterEntry(entry.getName()))images.add(entry);
                }
                images.sort((left,right)->preferredImageName(left.getName(),right.getName()));
                // Only try the first few genuine pages/explicit covers.
                // Do not scan or decode an entire archive for its thumbnail.
                for(int i=0;i<Math.min(3,images.size());i++){
                    if(Thread.currentThread().isInterrupted())
                        throw new InterruptedIOException("Cover loading cancelled");
                    java.util.zip.ZipEntry entry=images.get(i);
                    if(entry.getSize()<0||entry.getSize()>memberBudget||
                       entry.getCompressedSize()<0||entry.getCompressedSize()>memberBudget)continue;
                    try{
                        BitmapFactory.Options bounds=new BitmapFactory.Options();
                        bounds.inJustDecodeBounds=true;
                        try(InputStream image=boundedMember(zip.getInputStream(entry),memberBudget)){
                            BitmapFactory.decodeStream(image,null,bounds);
                        }
                        if(bounds.outWidth<=0||bounds.outHeight<=0)continue;
                        int sample=1;
                        while(bounds.outWidth/sample>760||bounds.outHeight/sample>1240)sample*=2;
                        BitmapFactory.Options options=new BitmapFactory.Options();
                        options.inSampleSize=sample;
                        options.inPreferredConfig=Bitmap.Config.RGB_565;
                        try(InputStream image=boundedMember(zip.getInputStream(entry),memberBudget)){
                            Bitmap bitmap=BitmapFactory.decodeStream(image,null,options);
                            if(bitmap!=null)return bitmap;
                        }
                    }catch(InterruptedIOException interrupted){throw interrupted;}
                    catch(IOException unavailable){
                        android.util.Log.i("FG_COVER","Archive image unavailable: "+unavailable.getClass().getSimpleName());
                    }
                }
                return null;
            }
        }
    }
    private static InputStream boundedMember(InputStream source,long budget){
        return new FilterInputStream(source){
            private long remaining=budget;
            private void check()throws IOException{
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Cover cancelled");
                if(remaining<=0)throw new IOException("Cover member budget reached");
            }
            @Override public int read()throws IOException{
                check();int value=in.read();if(value>=0)remaining--;return value;
            }
            @Override public int read(byte[] b,int offset,int count)throws IOException{
                if(count==0)return 0;
                check();int n=in.read(b,offset,(int)Math.min(count,remaining));
                if(n>0)remaining-=n;return n;
            }
            @Override public long skip(long count)throws IOException{
                if(count<=0)return 0;
                check();long n=in.skip(Math.min(count,remaining));remaining-=n;return n;
            }
            @Override public int available()throws IOException{
                return (int)Math.min(remaining,in.available());
            }
        };
    }
    /** Prefer the actual archive index; keep the bounded sequential prefix
     * as a fallback for providers that cannot expose random access. */
    private static Bitmap decodeCloudArchiveCover(Context ctx,Uri uri,long size)
        throws IOException {
        File local=RemoteBookSpool.completedFile(ctx,uri,size);
        if(local!=null){
            try(java.util.zip.ZipFile zip=new java.util.zip.ZipFile(local)){
                java.util.zip.ZipEntry selected=null;
                java.util.Enumeration<? extends java.util.zip.ZipEntry> all=zip.entries();
                while(all.hasMoreElements()){
                    java.util.zip.ZipEntry item=all.nextElement();
                    if(item.isDirectory()||!rasterEntry(item.getName()))continue;
                    if(selected==null||preferredImageName(item.getName(),selected.getName())<0)
                        selected=item;
                }
                if(selected!=null&&selected.getSize()<=7L*1024*1024){
                    try(InputStream image=zip.getInputStream(selected)){
                        return decodeBoundedCover(image,selected.getSize());
                    }
                }
            }catch(Exception error){
                throw new IOException("Cached cloud cover could not be decoded",error);
            }
        }
        try{
            Bitmap indexed=decodeSeekableCover(ctx,uri,size);
            if(indexed!=null)return indexed;
        }catch(InterruptedIOException cancelled){throw cancelled;}
        catch(IOException unavailable){
            android.util.Log.i("FG_COVER","Indexed cover unavailable: "+unavailable.getClass().getSimpleName());
        }
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Cover cancelled");
        final long limit=4L*1024*1024;
        try(InputStream network=ctx.getContentResolver().openInputStream(uri)){
            if(network==null)return null;
            InputStream bounded=new java.io.FilterInputStream(network){
                long used=0;
                @Override public int read()throws IOException{
                    if(used>=limit)throw new IOException("Cloud cover prefix budget reached");
                    int b=in.read();if(b>=0)used++;return b;
                }
                @Override public int read(byte[] buffer,int off,int len)throws IOException{
                    if(used>=limit)throw new IOException("Cloud cover prefix budget reached");
                    int n=in.read(buffer,off,(int)Math.min(len,limit-used));
                    if(n>0)used+=n;return n;
                }
            };
            java.util.zip.ZipInputStream zip=new java.util.zip.ZipInputStream(
                new BufferedInputStream(bounded,64*1024));
            for(int entries=0;entries<80;entries++){
                java.util.zip.ZipEntry item=zip.getNextEntry();
                if(item==null)break;
                if(!item.isDirectory()&&rasterEntry(item.getName())&&
                    item.getSize()<=7L*1024*1024){
                    java.io.ByteArrayOutputStream image=new java.io.ByteArrayOutputStream();
                    byte[] bytes=new byte[32768];int count;
                    while((count=zip.read(bytes))!=-1){
                        if(image.size()+count>7*1024*1024)return null;
                        image.write(bytes,0,count);
                    }
                    byte[] content=image.toByteArray();
                    Bitmap bitmap=decodeBoundedCover(content);
                    if(bitmap!=null)return bitmap;
                }else{
                    // Skip data, but never exceed the bounded provider reads.
                    zip.closeEntry();
                }
            }
        }catch(IOException notAvailable){
            android.util.Log.i("FG_COVER","No cover in first 4 MiB of cloud ZIP: "+
                notAvailable.getMessage());
        }
        return null;
    }
    private static Bitmap decodeBoundedCover(InputStream image,long expected)throws IOException{
        if(expected<0||expected>7L*1024*1024)return null;
        ByteArrayOutputStream data=new ByteArrayOutputStream((int)Math.min(expected,128*1024));
        byte[] buffer=new byte[32768];int n;
        while((n=image.read(buffer))!=-1){
            if(data.size()+n>7*1024*1024)return null;
            data.write(buffer,0,n);
        }
        return decodeBoundedCover(data.toByteArray());
    }
    private static Bitmap decodeBoundedCover(byte[] content){
        BitmapFactory.Options bounds=new BitmapFactory.Options();
        bounds.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(content,0,content.length,bounds);
        if(bounds.outWidth<=0||bounds.outHeight<=0)return null;
        int sample=1;
        while(bounds.outWidth/sample>760||bounds.outHeight/sample>1240){
            if(sample>1<<20)return null;
            sample*=2;
        }
        BitmapFactory.Options options=new BitmapFactory.Options();
        options.inSampleSize=sample;options.inPreferredConfig=Bitmap.Config.RGB_565;
        return BitmapFactory.decodeByteArray(content,0,content.length,options);
    }
    private static boolean rasterEntry(String name){
        String n=name.toLowerCase(Locale.ROOT);
        return !n.startsWith(".")&&!n.contains("__macosx")&&!n.contains("/._")&&
            (n.endsWith(".png")||n.endsWith(".jpg")||n.endsWith(".jpeg")||n.endsWith(".webp"));
    }
    private static int preferredImageName(String a,String b){
        String x=a.toLowerCase(Locale.ROOT),y=b.toLowerCase(Locale.ROOT);
        boolean ca=x.contains("cover"),cb=y.contains("cover");
        if(ca!=cb)return ca?-1:1;
        // Use the reader's actual numeric ordering (1, 2, 10).
        return BookArchive.compareNatural(x,y);
    }
    private static Bitmap decode(Context ctx,Uri uri,String name) throws IOException{
        String lower=name.toLowerCase(Locale.ROOT);
        if(lower.endsWith(".pdf")){
            try(ParcelFileDescriptor fd=ctx.getContentResolver().openFileDescriptor(uri,"r")){
                if(fd==null)return null;
                try(PdfRenderer renderer=new PdfRenderer(fd)){
                    if(renderer.getPageCount()==0)return null;
                    try(PdfRenderer.Page page=renderer.openPage(0)){
                        int w=360,h=Math.min(660,Math.max(1,360*page.getHeight()/Math.max(1,page.getWidth())));
                        Bitmap bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
                        bitmap.eraseColor(android.graphics.Color.WHITE);
                        page.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                        return bitmap;
                    }
                }
            }
        }
        if(isArchive(name)){
            try(BookArchive book=new BookArchive(ctx,uri,lower.endsWith(".epub"))){
                if(!lower.endsWith(".epub")&&book.imageCount()==0)return null;
                // EPUB: honor package cover metadata. ZIP/CBZ: use the first
                // actual numbered image, not an arbitrary filename farther in.
                String candidate=book.preferredCover();
                if(candidate==null)return null;
                try(InputStream bounds=book.coverStream(candidate)){
                    BitmapFactory.Options meta=new BitmapFactory.Options();
                    meta.inJustDecodeBounds=true;BitmapFactory.decodeStream(bounds,null,meta);
                    if(meta.outWidth<=0||meta.outHeight<=0)return null;
                    int ratio=1;
                    while(meta.outWidth/ratio>380*2||meta.outHeight/ratio>620*2)ratio*=2;
                    BitmapFactory.Options opts=new BitmapFactory.Options();
                    opts.inSampleSize=ratio;opts.inPreferredConfig=Bitmap.Config.RGB_565;
                    try(InputStream image=book.coverStream(candidate)){
                        return BitmapFactory.decodeStream(image,null,opts);
                    }
                }
            }catch(Exception e){throw new IOException("Cover not available: "+e.getMessage(),e);}
        }
        try(InputStream bounds=ctx.getContentResolver().openInputStream(uri)){
            if(bounds==null)return null;
            BitmapFactory.Options meta=new BitmapFactory.Options();
            meta.inJustDecodeBounds=true;BitmapFactory.decodeStream(bounds,null,meta);
            if(meta.outWidth<=0||meta.outHeight<=0)return null;
            int ratio=1;
            while(meta.outWidth/ratio>380*2||meta.outHeight/ratio>620*2)ratio*=2;
            BitmapFactory.Options opts=new BitmapFactory.Options();
            opts.inSampleSize=ratio;opts.inPreferredConfig=Bitmap.Config.RGB_565;
            try(InputStream input=ctx.getContentResolver().openInputStream(uri)){
                return input==null?null:BitmapFactory.decodeStream(input,null,opts);
            }
        }
    }
    private static String hash(String input){
        try{
            byte[] digest=MessageDigest.getInstance("SHA-256").digest(
                input.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder s=new StringBuilder();
            for(byte b:digest)s.append(String.format(Locale.ROOT,"%02x",b&0xff));
            return s.toString();
        }catch(Exception e){return Integer.toHexString(input.hashCode());}
    }
}
