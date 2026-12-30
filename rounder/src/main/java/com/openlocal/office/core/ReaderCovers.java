package com.openlocal.office.core;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.pdf.PdfRenderer;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.CRC32;

/** Bounded, disk-cached cover extraction. Large cloud ZIPs never get
 * downloaded just to populate an attractive bookshelf.
 */
public final class ReaderCovers {
    private ReaderCovers(){}
    /** A remote archive cover must never force a complete cloud transfer
     * while building a listing. Preserve covers already in the local cache. */
    public static boolean isExpensiveCloudCover(Uri uri,String name){
        if(uri==null||name==null)return false;
        return FgTeraboxDocumentsProvider.AUTHORITY.equals(uri.getAuthority()) &&
            (isArchive(name)||"folder-cover.jpg".equals(name));
    }
    /** A reconnected document provider can recycle URI, size and mtime.
     * Nexus supplies a scoped digest; legacy unbound readers retain their
     * own key space but cannot supply a cover to a newly granted folder. */
    public static String deviceKey(String kind,String uri,long size,long modified,String grant){
        String bytes=Long.toString(size),stamp=Long.toString(modified);
        return grant==null||grant.isEmpty()?FgDerivedPreviewCache.identity(kind,uri,bytes,stamp):
            FgDerivedPreviewCache.identity(kind+"-grant",uri,bytes,stamp,grant);
    }
    private static final class CoverIdentity {
        final String key,scope,path,objectId,md5;
        final long size,modified;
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
                path=FgTeraboxDocumentsProvider.cloudPath(uri);
                if("0".equals(objectId))objectId="";
                FgCloudRevision.Selection selected=FgTeraboxDocumentsProvider.revisionForUri(uri);
                if(selected!=null){
                    String selectedId=Long.toString(selected.objectId);
                    if(!path.equals(selected.path)||size>=0&&size!=selected.size||modified>0&&modified!=selected.modified||
                        !objectId.isEmpty()&&!objectId.equals(selectedId))
                        throw new IOException("Selected cover revision changed");
                    size=selected.size;modified=selected.modified;objectId=selectedId;
                }
                String checksum=selected==null?null:selected.md5;
                FgTeraboxSearchIndex.PreviewMetadata indexed=(modified<=0||objectId.isEmpty()||checksum==null)?
                    FgTeraboxSearchIndex.cachedPreviewMetadata(ctx,cloud,path,size):null;
                if(indexed!=null&&(modified<=0||modified==indexed.modified)&&
                    (objectId.isEmpty()||objectId.equals(indexed.objectId))&&(size<0||size==indexed.size)){
                    if(modified<=0)modified=indexed.modified;
                    if(objectId.isEmpty())objectId=indexed.objectId;
                    if(size<0)size=indexed.size;
                    if(checksum==null)checksum=indexed.checksum;
                }
                md5=checksum;
                key=FgDerivedPreviewCache.cloudPreparedIdentity(scope,path,objectId,size,modified,"book-cover",md5);
            }else{
                path="";md5=null;
                key=deviceKey("book-cover",uri.toString(),size,modified,objectId);
            }
            this.objectId=objectId;this.size=size;this.modified=modified;
            durable=modified>0&&size>=0;
        }
        void verify()throws IOException{if(cloud!=null)cloud.requireScope(scope);}
        FgDerivedPreviewCache.Produced generate(Context ctx,Uri uri,String name)throws Exception{
            FgCloudPreviewRevision pin=cloud==null?null:
                FgCloudPreviewRevision.observe(cloud,scope,path,objectId,size,modified,md5);
            Uri exact=pin==null||pin.selection()==null?uri:FgTeraboxDocumentsProvider.uriForAccountSelection(scope,pin.selection());
            Bitmap bitmap=generateBitmap(ctx,exact,name,size);
            try{
                if(pin!=null)pin.verify(cloud);
                return new FgDerivedPreviewCache.Produced(bitmap,pin==null?durable:pin.durable());
            }catch(Exception changed){if(bitmap!=null)bitmap.recycle();throw changed;}
        }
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
                ()->identity.generate(ctx,source,name));
            try{identity.verify();return result;}catch(IOException changed){result.close();throw changed;}
        }catch(InterruptedException interrupted){
            Thread.currentThread().interrupt();throw new InterruptedIOException("Cover loading interrupted");
        }catch(IOException error){throw error;}
        catch(Exception unavailable){throw new IOException("Cover not available",unavailable);}
    }
    /** Same versioned cache key for native Nexus and the Rounder cover API. */
    public static Bitmap load(Context ctx,Uri source,String name,long size,long modified,String objectId)throws Exception{
        return load(ctx,source,name,size,modified,objectId,false);
    }
    public static Bitmap load(Context ctx,Uri source,String name,long size,long modified,String objectId,boolean regenerate)throws Exception{
        CoverIdentity identity=new CoverIdentity(ctx,source,size,modified,objectId==null?"":objectId);
        FgDerivedPreviewCache.Generator generator=()->identity.generate(ctx,source,name);
        Bitmap result=regenerate?FgDerivedPreviewCache.regenerate(ctx,identity.key,generator):
            FgDerivedPreviewCache.load(ctx,identity.key,generator);
        identity.verify();return result;
    }
    /** Extraction only. A caller already holding a derived-cache generator
     * must use this rather than recursively entering the cache lock. */
    public static Bitmap generateBitmap(Context ctx,Uri source,String name,long size)throws IOException{
        String lower=name.toLowerCase(Locale.ROOT);
        if(FgTeraboxDocumentsProvider.AUTHORITY.equals(source.getAuthority())&&
            (lower.endsWith(".rar")||lower.endsWith(".cbr")))
            throw new IOException("Selective RAR cover extraction is not available for this cloud source");
        // A cover request must never enter BookArchive's whole-document spool.
        // Both device and cloud ZIP/EPUB originals use the selective reader.
        Bitmap bitmap;
        try{
            bitmap=isArchive(name)?decodeArchiveCover(ctx,source,size,lower.endsWith(".epub")):decode(ctx,source,name);
        }catch(OutOfMemoryError pressure){throw new IOException("Actual preview decoding workspace unavailable",pressure);}
        if(bitmap==null)throw new IOException("No supported illustration/cover");
        // Consumers of the existing cover stream expect opaque color pixels.
        bitmap.setHasAlpha(false);
        return bitmap;
    }
    private static boolean isArchive(String filename){
        String s=filename.toLowerCase(Locale.ROOT);
        return s.endsWith(".zip")||s.endsWith(".cbz")||s.endsWith(".epub");
    }
    /** The ordinary reader already has an exact disk-backed ZIP64
     * directory. Reuse it here instead of reopening 30,000-entry or 12MiB
     * in-memory preview limits. Only selected verified members are expanded. */
    private static Bitmap decodeIndexedCover(Context ctx,ParcelFileDescriptor descriptor,long size,boolean epub)throws IOException{
        try(EpubMetadataLease lease=new EpubMetadataLease(ctx);
            SeekableZip zip=new SeekableZip(descriptor,new File(lease.directory,"directory.sqlite"))){
            if(size>=0&&zip.size()!=size)throw new IOException("Cloud archive length changed");
            if(epub){
                try(EpubPackageIndex index=EpubPackageIndex.openPreview(zip,new File(lease.directory,"package.sqlite"))){
                    return selectCover(ctx,zip,index);
                }catch(IOException unavailable){throw unavailable;}
                catch(InterruptedException stopped){Thread.currentThread().interrupt();throw new InterruptedIOException("EPUB preview stopped");}
                catch(Exception unavailable){throw new IOException("Exact EPUB preview unavailable",unavailable);}
            }
            return selectCover(ctx,zip,null);
        }
    }
    private static Bitmap memberPreview(Context ctx,SeekableZip zip,ZipEntry entry)throws IOException{
        if(entry==null||entry.isDirectory()||entry.getSize()<=0||entry.getCrc()<0)return null;
        // The temporary lease may be bounded by the actual free reserve and
        // the known exact member extent, not an arbitrary image-byte limit.
        // verifiedMember must reach EOF before any pixels can be certified.
        try(InputStream image=zip.verifiedMember(entry);
            FgRounderOriginalPreviews.OriginalSourceLease source=FgRounderOriginalPreviews.stageSelectedOriginal(ctx,image,entry.getSize())){
            try{return FgRounderOriginalPreviews.decodePreviewSource(source.source());}
            catch(android.graphics.ImageDecoder.DecodeException malformed){
                // Exact complete member exists but its pixels cannot be
                // decoded. A genuine alternative raster page may be usable.
                return null;
            }catch(IllegalArgumentException unsupported){return null;}
        }
    }
    private static Bitmap selectCover(Context ctx,SeekableZip zip,EpubPackageIndex epub)throws IOException{
        String declared=epub==null?null:epub.cover();
        if(declared!=null){
            Bitmap cover=memberPreview(ctx,zip,zip.getEntry(declared));
            if(cover==null)throw new IOException("The actual declared EPUB cover cannot be decoded");
            return cover;
        }
        if(epub!=null&&epub.coverDeclared())throw new IOException("Declared EPUB cover is not yet supported");
        boolean foundRaster=false;
        for(boolean named:new boolean[]{true,false}){
            long after=0;
            while(true){
                EpubMetadataLease.active();
                List<SeekableZip.CoverCandidate> page=zip.coverCandidates(after,32,named);
                if(page.isEmpty())break;
                for(SeekableZip.CoverCandidate candidate:page){
                    EpubMetadataLease.active();foundRaster=true;after=candidate.ordinal();
                    Bitmap pixels=memberPreview(ctx,zip,candidate.member());
                    if(pixels!=null)return pixels;
                }
            }
        }
        // No declared cover and no supported raster member anywhere in the
        // complete directory: an actual first native reading text page may
        // be shown. Never mask a failed raster decode with fictional art.
        if(epub!=null&&!foundRaster)return FgEpubTextPreview.first(zip,epub);
        return null;
    }
    private static boolean rasterEntry(String name){
        String n=name.toLowerCase(Locale.ROOT);
        return !n.startsWith(".")&&!n.contains("__macosx")&&!n.contains("/._")&&
            (n.endsWith(".png")||n.endsWith(".jpg")||n.endsWith(".jpeg")||n.endsWith(".webp")||
                n.endsWith(".gif")||n.endsWith(".avif")||n.endsWith(".bmp"));
    }
    private static Bitmap decodeArchiveCover(Context ctx,Uri uri,long size,boolean epub)throws IOException{
        try(ParcelFileDescriptor fd=ctx.getContentResolver().openFileDescriptor(uri,"r")){
            if(fd==null)throw new IOException("Archive source unavailable");
            try{android.system.Os.lseek(fd.getFileDescriptor(),0L,android.system.OsConstants.SEEK_CUR);}
            catch(android.system.ErrnoException notSeekable){
                if(FgTeraboxDocumentsProvider.AUTHORITY.equals(uri.getAuthority()))
                    throw new IOException("Selective cloud archive preview requires exact random access",notSeekable);
                // Preserve local pipe-only first-image access without a
                // whole archive spool or a fixed entry/expanded byte cap.
                fd.close();
                return decodeLocalPipeCover(ctx,uri);
            }
            return decodeIndexedCover(ctx,fd,size,epub);
        }
    }
    private static Bitmap decodeLocalPipeCover(Context ctx,Uri uri)throws IOException{
        try(EpubMetadataLease lease=new EpubMetadataLease(ctx);
            InputStream input=ctx.getContentResolver().openInputStream(uri)){
            if(input==null)throw new IOException("Archive stream unavailable");
            try(ZipInputStream zip=new ZipInputStream(new BufferedInputStream(input,64*1024))){
                byte[] block=new byte[65536];
                for(ZipEntry e;(e=zip.getNextEntry())!=null;){
                    EpubMetadataLease.active();
                    if(e.isDirectory()||!rasterEntry(e.getName())){
                        for(int n;(n=zip.read(block))!=-1;){EpubMetadataLease.active();if(n==0)throw new IOException("Archive stream made no progress");}
                        zip.closeEntry();continue;
                    }
                    File stage=new File(lease.directory,"preview-member");
                    CRC32 crc=new CRC32();long bytes=0;
                    try{
                        try(FileOutputStream out=new FileOutputStream(stage)){
                            for(int n;(n=zip.read(block))!=-1;){
                                EpubMetadataLease.active();if(n==0)throw new IOException("Archive image stream made no progress");
                                EpubMetadataLease.available(lease.directory);out.write(block,0,n);crc.update(block,0,n);
                                bytes=Math.addExact(bytes,n);
                            }
                        }
                        zip.closeEntry();
                        if(e.getSize()!=bytes||e.getCrc()!=crc.getValue())throw new IOException("Selected archive member extent or CRC differs");
                        if(bytes>0)try{return FgRounderOriginalPreviews.decodePreviewSource(android.graphics.ImageDecoder.createSource(stage));}
                        catch(android.graphics.ImageDecoder.DecodeException unsupported){}
                        catch(IllegalArgumentException unsupported){}
                    }finally{if(stage.exists()&&!stage.delete())throw new IOException("Temporary preview member cleanup pending");}
                }
            }
        }
        return null;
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
