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
    private static byte[] read(SeekableZip zip,ZipEntry e,int bound)throws IOException{
        if(e.isDirectory()||e.getSize()<=0||e.getSize()>bound||e.getCompressedSize()>bound)
            throw new IOException("Package thumbnail member exceeds decoding workspace");
        ByteArrayOutputStream out=new ByteArrayOutputStream((int)e.getSize());
        CRC32 crc=new CRC32();
        try(InputStream in=zip.officeMember(e)){
            byte[] buf=new byte[32768];int n;
            while((n=in.read(buf))!=-1){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Package thumbnail cancelled");
                if(n==0||n>e.getSize()-out.size())throw new IOException("Invalid package thumbnail extent");
                out.write(buf,0,n);crc.update(buf,0,n);
            }
        }
        if(out.size()!=e.getSize()||crc.getValue()!=e.getCrc())throw new IOException("Package thumbnail CRC/extent mismatch");
        return out.toByteArray();
    }
    private static String opcThumbnail(SeekableZip zip)throws Exception{
        ZipEntry relationships=zip.getEntry("_rels/.rels");
        if(relationships==null)return null;
        XmlPullParser parser=Xml.newPullParser();
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true);
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false);
        parser.setInput(new ByteArrayInputStream(read(zip,relationships,2*1024*1024)),null);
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
        return selected;
    }
    public static Bitmap extract(Context c,Uri uri,String name,long expectedSize)throws Exception{
        String ext=extension(name);
        if(!supported(name))return null;
        try(ParcelFileDescriptor fd=c.getContentResolver().openFileDescriptor(uri,"r")){
            if(fd==null)throw new IOException("Package original unavailable");
            try(SeekableZip zip=new SeekableZip(fd,30000,12L*1024*1024)){
                if(expectedSize>=0&&zip.size()!=expectedSize)throw new IOException("Package original extent changed");
                String member=opc(ext)?opcThumbnail(zip):ext.equals("kra")?"preview.png":"Thumbnails/thumbnail.png";
                if(member==null)return null;
                ZipEntry entry=zip.getEntry(member);
                if(entry==null){
                    if(opc(ext))throw new IOException("Declared thumbnail is absent");
                    return null;
                }
                if(entry.getSize()>24L*1024*1024||entry.getCompressedSize()>24L*1024*1024)return null;
                byte[] bytes=read(zip,entry,24*1024*1024);
                try{return FgRounderOriginalPreviews.decodePreviewSource(android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes)));}
                catch(InterruptedIOException interrupted){throw interrupted;}
                catch(IOException unusable){
                    // The declared bytes were read in full and passed the ZIP CRC;
                    // a decoder cannot turn them into a supported visual cover.
                    return null;
                }
            }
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
