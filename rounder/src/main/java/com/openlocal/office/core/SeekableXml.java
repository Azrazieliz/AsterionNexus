package com.openlocal.office.core;

import android.util.Xml;
import org.xmlpull.v1.XmlPullParser;
import java.io.*;
import java.util.function.BooleanSupplier;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;

/** Strict streaming office-member XML with exact local header, declared
 * extent and CRC verification. No whole-member byte array, DTD or external
 * entities. A stopped/failed parse never certifies a partial projection. */
public final class SeekableXml {
    private SeekableXml(){}
    public interface Token{void visit(XmlPullParser p,int event)throws Exception;}
    private static void active(BooleanSupplier stop)throws InterruptedIOException{
        if(stop.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("Document preview cancelled");
    }
    public static boolean text(int event){return event==XmlPullParser.TEXT||event==XmlPullParser.CDSECT||event==XmlPullParser.ENTITY_REF||event==XmlPullParser.IGNORABLE_WHITESPACE;}
    public static void parse(SeekableZip zip,String path,BooleanSupplier stop,Token token)throws Exception{
        ZipEntry entry=zip.getEntry(path);if(entry==null||entry.isDirectory()||entry.getSize()<0||entry.getCrc()<0)throw new IOException("Missing required document XML member");
        final CRC32 crc=new CRC32();final long[] count={0};
        try(InputStream checked=new FilterInputStream(zip.officeMember(entry)){
            private void consumed(long n)throws IOException{count[0]=Math.addExact(count[0],n);if(count[0]>entry.getSize())throw new IOException("Document member exceeds its declared extent");}
            @Override public int read()throws IOException{active(stop);int n=in.read();if(n>=0){consumed(1);crc.update(n);}return n;}
            @Override public int read(byte[] b,int off,int len)throws IOException{active(stop);int n=in.read(b,off,len);if(n>0){consumed(n);crc.update(b,off,n);}return n;}
            @Override public long skip(long n)throws IOException{if(n<=0)return 0;byte[] b=new byte[(int)Math.min(n,32768L)];long skipped=0;while(skipped<n){int got=read(b,0,(int)Math.min(n-skipped,b.length));if(got<=0)break;skipped+=got;}return skipped;}
            @Override public boolean markSupported(){return false;}
        }){
            XmlPullParser parser=Xml.newPullParser();parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true);
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false);parser.setInput(checked,null);
            for(int event=parser.nextToken();event!=XmlPullParser.END_DOCUMENT;event=parser.nextToken()){
                active(stop);if(event==XmlPullParser.DOCDECL)throw new IOException("Document DTD prohibited");
                if(event==XmlPullParser.ENTITY_REF&&parser.getText()==null)throw new IOException("Unresolved document entity");
                token.visit(parser,event);
            }
            byte[] remaining=new byte[32768];for(int n;(n=checked.read(remaining))!=-1;){active(stop);if(n==0)throw new EOFException("Incomplete document XML read");}
            if(count[0]!=entry.getSize()||crc.getValue()!=entry.getCrc())throw new IOException("Document member changed or was truncated");
        }
        active(stop);
    }
}
