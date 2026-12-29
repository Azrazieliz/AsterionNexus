package com.openlocal.office.core;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.util.Xml;
import org.xmlpull.v1.XmlPullParser;
import java.io.*;
import java.util.Locale;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;

/** Extract only the format's actual designated package thumbnail. No arbitrary
 * member, texture, asset or rendered placeholder is a document/model preview. */
public final class FgEmbeddedPackagePreview {
    private static final String REL_NS="http://schemas.openxmlformats.org/package/2006/relationships";
    private static final String THUMB_REL="http://schemas.openxmlformats.org/package/2006/relationships/metadata/thumbnail";
    public static final String CACHE_KIND="package-cover-v1";
    private FgEmbeddedPackagePreview(){}
    private static String extension(String name){
        int dot=name.lastIndexOf('.');
        return dot<0?"":name.substring(dot+1).toLowerCase(Locale.ROOT);
    }
    private static boolean opc(String ext){
        return ext.matches("docx|xlsx|pptx");
    }
    public static boolean supported(String name){
        String ext=extension(name);
        return opc(ext)||ext.matches("odt|ods|odp|odg|ora|kra");
    }
    /** CRC and length verified through a streamed member, not an array
     * allocated according to attacker-controlled declared bytes. */
    private static final class VerifiedMember extends FilterInputStream{
        private final ZipEntry entry;
        private final CRC32 crc=new CRC32();
        private long seen;
        private boolean verified;
        VerifiedMember(SeekableZip zip,ZipEntry e)throws IOException{
            super(zip.officeMember(e));entry=e;
            if(e.isDirectory()||e.getSize()<0||e.getCompressedSize()<0){
                in.close();throw new IOException("Invalid package member extent");
            }
        }
        private void record(byte[] b,int at,int n)throws IOException{
            if(n<0){
                if(seen!=entry.getSize()||crc.getValue()!=entry.getCrc())throw new IOException("Package member CRC/extent mismatch");
                verified=true;return;
            }
            if(n==0||n>entry.getSize()-seen)throw new IOException("Invalid package member extent");
            crc.update(b,at,n);seen+=n;
        }
        @Override public int read(byte[] b,int at,int length)throws IOException{
            if(length==0)return 0;
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Package thumbnail cancelled");
            int n=in.read(b,at,(int)Math.min(length,Math.max(1L,entry.getSize()-seen)));
            record(b,at,n);return n;
        }
        @Override public int read()throws IOException{
            byte[] b=new byte[1];return read(b,0,1)<0?-1:b[0]&255;
        }
        @Override public long skip(long n)throws IOException{
            if(n<=0)return 0;
            byte[] buf=new byte[(int)Math.min(n,32768)];
            long done=0;
            while(done<n){int got=read(buf,0,(int)Math.min(buf.length,n-done));if(got<0)break;done+=got;}
            return done;
        }
        void finish()throws IOException{
            if(verified)return;
            byte[] buf=new byte[32768];
            while(read(buf)!=-1){}
        }
    }
    private static String opcThumbnail(SeekableZip zip)throws Exception{
        ZipEntry relationships=zip.getEntry("_rels/.rels");
        if(relationships==null)return null;
        XmlPullParser parser=Xml.newPullParser();
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true);
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false);
        try(VerifiedMember source=new VerifiedMember(zip,relationships)){
        parser.setInput(source,null);
        String selected=null;
        for(int event=parser.getEventType();event!=XmlPullParser.END_DOCUMENT;event=parser.nextToken()){
            if(event==XmlPullParser.DOCDECL||event==XmlPullParser.ENTITY_REF)throw new IOException("Unsafe package relationship XML");
            if(event!=XmlPullParser.START_TAG)continue;
            if(parser.getDepth()==1&&(!REL_NS.equals(parser.getNamespace())||!"Relationships".equals(parser.getName())))
                throw new IOException("Not an OPC relationship document");
            if(parser.getDepth()!=2||!REL_NS.equals(parser.getNamespace())||!"Relationship".equals(parser.getName())||
                !THUMB_REL.equals(parser.getAttributeValue(null,"Type")))continue;
            String mode=parser.getAttributeValue(null,"TargetMode");
            if(mode!=null&&!"Internal".equals(mode))continue;
            String target=parser.getAttributeValue(null,"Target");
            if(target==null)throw new IOException("Missing thumbnail relationship target");
            if(target.startsWith("/"))target=target.substring(1);
            // Honest abstention for escaped/external/ambiguous targets; no path traversal.
            if(!target.matches("[A-Za-z0-9_./ -]+")||target.contains("//")||target.contains("\\")||
                java.util.Arrays.asList(target.split("/")).contains("..")||java.util.Arrays.asList(target.split("/")).contains("."))
                throw new IOException("Unsupported thumbnail relationship target");
            if(selected!=null)throw new IOException("Ambiguous package thumbnails");
            selected=target;
        }
        source.finish();
        return selected;
        }
    }
    public static Bitmap extract(Context c,Uri uri,String name,long expectedSize)throws Exception{
        String ext=extension(name);
        if(!supported(name))return null;
        try(ParcelFileDescriptor fd=c.getContentResolver().openFileDescriptor(uri,"r")){
            if(fd==null)throw new IOException("Package original unavailable");
            String member=ext.equals("kra")?"preview.png":"Thumbnails/thumbnail.png";
            if(opc(ext)){
                try(SeekableZip relationships=SeekableZip.exactMember(fd,"_rels/.rels")){
                    if(expectedSize>=0&&relationships.size()!=expectedSize)throw new IOException("Package original extent changed");
                    member=opcThumbnail(relationships);
                }
            }
            if(member==null)return null;
            try(SeekableZip zip=SeekableZip.exactMember(fd,member)){
                if(expectedSize>=0&&zip.size()!=expectedSize)throw new IOException("Package original extent changed");
                ZipEntry entry=zip.getEntry(member);
                if(entry==null){
                    if(opc(ext))throw new IOException("Declared thumbnail is absent");
                    return null;
                }
                if(entry.getSize()==0)return null;
                // Stage only the exact designated image member, not the
                // original package. The existing private cross-process slot
                // acquires current storage and protects cleanup, while the
                // member stream verifies CRC/extent before decoding. A
                // resource denial is propagated for a later retry.
                try(VerifiedMember bytes=new VerifiedMember(zip,entry);
                    FgRounderOriginalPreviews.OriginalSourceLease lease=FgRounderOriginalPreviews.stageSelectedOriginal(c,bytes,entry.getSize())){
                    bytes.finish();
                    try{return FgRounderOriginalPreviews.decodePreviewSource(lease.source());}
                    catch(InterruptedIOException interrupted){throw interrupted;}
                    catch(android.graphics.ImageDecoder.DecodeException unusable){
                        // This member was read in full and passed the CRC;
                        // unsupported or corrupt encoded pixels really are
                        // not a valid preview. Decoder resource/IO errors
                        // remain an incomplete attempt, not an absence.
                        if(unusable.getError()==android.graphics.ImageDecoder.DecodeException.SOURCE_MALFORMED_DATA||
                           unusable.getError()==android.graphics.ImageDecoder.DecodeException.SOURCE_INCOMPLETE)return null;
                        throw unusable;
                    }
                }
            }
        }catch(OutOfMemoryError unavailable){
            throw new IOException("Package thumbnail workspace is not available",unavailable);
        }
    }
    private static final class NoThumbnail extends IOException{}
    public static Bitmap prepareCloud(Context c,FgTeraboxClient cloud,String path,String name,long size,long modified,String objectId,String md5)throws Exception{
        String scope=cloud.metadataScope();cloud.requireScope(scope);
        if(md5==null||!md5.matches("[0-9a-f]{32}"))throw new IOException("Checksum-qualified package revision not yet available");
        String key=FgDerivedPreviewCache.cloudPreparedIdentity(scope,path,objectId,size,modified,CACHE_KIND,md5);
        try{
            Bitmap result=FgDerivedPreviewCache.load(c,key,()->{
                FgCloudPreviewRevision pin=FgCloudPreviewRevision.observe(cloud,scope,path,objectId,size,modified,md5);
                FgCloudRevision.Selection selection=pin.selection();
                if(selection==null||!pin.durable())throw new IOException("Package selection unavailable");
                Bitmap bitmap=extract(c,FgTeraboxDocumentsProvider.uriForAccountSelection(scope,selection),name,size);
                try{
                    pin.verify(cloud);
                    if(bitmap==null)throw new NoThumbnail();
                    return new FgDerivedPreviewCache.Produced(bitmap,true);
                }catch(Exception changed){if(bitmap!=null)bitmap.recycle();throw changed;}
            });
            cloud.requireScope(scope);return result;
        }catch(NoThumbnail absent){return null;}
    }
}
