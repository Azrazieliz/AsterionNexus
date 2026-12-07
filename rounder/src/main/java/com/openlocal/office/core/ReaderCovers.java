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
    private static final class CoverIdentity {
        final String key,scope;
        final FgTeraboxClient cloud;
        final boolean durable;
        CoverIdentity(Context ctx,Uri uri,long size,long modified,String objectId)throws IOException{
            if(uri!=null&&FgTeraboxDocumentsProvider.AUTHORITY.equals(uri.getAuthority()))
                modified=FgCloudRevision.canonicalMillis(modified);
            if(uri==null)throw new IOException("Missing cover identity");
            cloud=FgTeraboxDocumentsProvider.AUTHORITY.equals(uri.getAuthority())?
                FgTeraboxDocumentsProvider.clientForUri(ctx,uri):null;
            scope=cloud==null?"":cloud.metadataScope();
            if(cloud!=null){
                cloud.requireScope(scope);
                String path=FgTeraboxDocumentsProvider.cloudPath(uri);
                if("0".equals(objectId))objectId="";
                FgTeraboxSearchIndex.PreviewMetadata indexed=(modified<=0||objectId.isEmpty())?
                    FgTeraboxSearchIndex.cachedPreviewMetadata(ctx,cloud,path,size):null;
                if(indexed!=null&&(modified<=0||modified==indexed.modified)){
                    if(modified<=0)modified=indexed.modified;
                    if(objectId.isEmpty())objectId=indexed.objectId;
                    if(size<0)size=indexed.size;
                }
                key=FgDerivedPreviewCache.cloudIdentity(scope,path,objectId,size,modified,"book-cover");
            }else key=FgDerivedPreviewCache.identity("book-cover",uri.toString(),Long.toString(size),Long.toString(modified));
            durable=modified>0&&size>=0;
        }
        void verify()throws IOException{if(cloud!=null)cloud.requireScope(scope);}
    }
    public static boolean hasCached(Context ctx,Uri uri,long size,long modified){
        try{
            CoverIdentity identity=new CoverIdentity(ctx,uri,size,modified,"");
            return FgDerivedPreviewCache.hasCached(ctx,identity.key);
        }catch(IOException unavailable){return false;}
    }
    public static InputStream open(Context ctx,Uri source,String name,long size,long lastModified)throws IOException{
        CoverIdentity identity=new CoverIdentity(ctx,source,size,lastModified,"");
        try{
            InputStream result=FgDerivedPreviewCache.open(ctx,identity.key,
                ()->new FgDerivedPreviewCache.Produced(generateBitmap(ctx,source,name,size),identity.durable));
            try{identity.verify();return result;}catch(IOException changed){result.close();throw changed;}
        }catch(InterruptedException interrupted){
            Thread.currentThread().interrupt();throw new InterruptedIOException("Cover loading interrupted");
        }catch(IOException error){throw error;}
        catch(Exception unavailable){throw new IOException("Cover not available",unavailable);}
    }
    /** Same versioned cache key for native Nexus and the Rounder cover API. */
    public static Bitmap load(Context ctx,Uri source,String name,long size,long modified,String objectId)throws Exception{
        CoverIdentity identity=new CoverIdentity(ctx,source,size,modified,objectId==null?"":objectId);
        Bitmap result=FgDerivedPreviewCache.load(ctx,identity.key,
            ()->new FgDerivedPreviewCache.Produced(generateBitmap(ctx,source,name,size),identity.durable));
        identity.verify();return result;
    }
    /** Extraction only. A caller already holding a derived-cache generator
     * must use this rather than recursively entering the cache lock. */
    public static Bitmap generateBitmap(Context ctx,Uri source,String name,long size)throws IOException{
        if(isArchive(name)&&size>64L*1024*1024&&
            !isExpensiveCloudCover(source,name)&&!seekable(ctx,source))
            throw new IOException("Archive needs a local/seekable copy before cover preview");
        String lower=name.toLowerCase(Locale.ROOT);
        if(FgTeraboxDocumentsProvider.AUTHORITY.equals(source.getAuthority())&&
            (lower.endsWith(".rar")||lower.endsWith(".cbr")))
            throw new IOException("Selective RAR cover extraction is not available for this cloud source");
        Bitmap bitmap=isExpensiveCloudCover(source,name)&&isArchive(name)?
            decodeCloudArchiveCover(ctx,source,size,lower.endsWith(".epub")):decode(ctx,source,name);
        if(bitmap==null)throw new IOException("No supported illustration/cover");
        // Consumers of the existing cover stream expect opaque color pixels.
        bitmap.setHasAlpha(false);
        return bitmap;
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
    private static Bitmap decodeSeekableCover(Context ctx,Uri uri,long size,boolean epub)throws IOException{
        final long memberBudget=24L*1024*1024;
        try(ParcelFileDescriptor descriptor=ctx.getContentResolver().openFileDescriptor(uri,"r")){
            if(descriptor==null)return null;
            return decodeIndexedCover(descriptor,size,epub);
        }
    }
    private static Bitmap decodeIndexedCover(ParcelFileDescriptor descriptor,long size,boolean epub)throws IOException{
            try(SeekableZip zip=new SeekableZip(descriptor,30000,12L*1024*1024)){
                if(size>=0&&zip.size()!=size)throw new IOException("Cloud archive length changed");
                final String declared=epub?BookArchive.manifestCover(zip):null;
                java.util.ArrayList<java.util.zip.ZipEntry> images=new java.util.ArrayList<>();
                java.util.Enumeration<? extends java.util.zip.ZipEntry> all=zip.entries();
                while(all.hasMoreElements()){
                    java.util.zip.ZipEntry entry=all.nextElement();
                    if(!entry.isDirectory()&&rasterEntry(entry.getName()))images.add(entry);
                }
                images.sort((left,right)->{
                    if(declared!=null){
                        boolean a=declared.equals(left.getName()),b=declared.equals(right.getName());
                        if(a!=b)return a?-1:1;
                    }
                    return preferredImageName(left.getName(),right.getName());
                });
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
                        while(bounds.outWidth/sample>1440||bounds.outHeight/sample>1440)sample*=2;
                        BitmapFactory.Options options=new BitmapFactory.Options();
                        options.inSampleSize=sample;
                        options.inPreferredConfig=Bitmap.Config.ARGB_8888;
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
    private static Bitmap decodeCloudArchiveCover(Context ctx,Uri uri,long size,boolean epub)
        throws IOException {
        File local=RemoteBookSpool.completedFile(ctx,uri,size);
        if(local!=null){
            try(ParcelFileDescriptor fd=ParcelFileDescriptor.open(local,ParcelFileDescriptor.MODE_READ_ONLY)){
                Bitmap indexed=decodeIndexedCover(fd,size,epub);
                if(indexed!=null)return indexed;
            }catch(InterruptedIOException cancelled){throw cancelled;}
            catch(IOException unavailable){
                android.util.Log.i("FG_COVER","Existing temporary book cover unavailable");
            }
        }
        try{
            Bitmap indexed=decodeSeekableCover(ctx,uri,size,epub);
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
                        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Cover cancelled");
                        if(count==0)throw new IOException("Incomplete archive cover read");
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
        }catch(InterruptedIOException cancelled){throw cancelled;}
        catch(IOException notAvailable){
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
        try{return FgRounderOriginalPreviews.decodePreviewSource(
            android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(content)));}
        catch(IOException|RuntimeException invalid){return null;}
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
                        double scale=Math.min(1440.0/Math.max(page.getWidth(),page.getHeight()),
                            Math.sqrt(1800000.0/((double)page.getWidth()*page.getHeight())));
                        int w=Math.max(1,(int)Math.floor(page.getWidth()*scale)),
                            h=Math.max(1,(int)Math.floor(page.getHeight()*scale));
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
                    while(meta.outWidth/ratio>1440||meta.outHeight/ratio>1440)ratio*=2;
                    BitmapFactory.Options opts=new BitmapFactory.Options();
                    opts.inSampleSize=ratio;opts.inPreferredConfig=Bitmap.Config.ARGB_8888;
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
            while(meta.outWidth/ratio>1440||meta.outHeight/ratio>1440)ratio*=2;
            BitmapFactory.Options opts=new BitmapFactory.Options();
            opts.inSampleSize=ratio;opts.inPreferredConfig=Bitmap.Config.ARGB_8888;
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
