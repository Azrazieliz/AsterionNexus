package com.asterion.nexus;

import android.content.Context;
import android.webkit.WebResourceResponse;
import com.openlocal.office.core.BookArchive;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlSerializer;
import java.io.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** A private, temporary passive reading projection for large genuine
 * XHTML. The exact source is streamed, never loaded as one Java string.
 * Only the selected main document is served; resources remain subject to
 * the existing exact BookArchive passive-resource and source-revision gate. */
final class NexusLargeEpubReader implements Closeable {
    private static final String POLICY="default-src 'none'; img-src https://fg-assets.invalid data:; "+
        "style-src 'unsafe-inline' https://fg-assets.invalid; font-src https://fg-assets.invalid; "+
        "script-src 'none'; frame-src 'none'; object-src 'none'; form-action 'none'";
    private static final Set<String> ACTIVE=Set.of("script","iframe","frame","frameset","object","embed","base");
    private final File file;
    final String url;
    final int generation;
    private NexusLargeEpubReader(File file,String url,int generation){this.file=file;this.url=url;this.generation=generation;}
    private static void active(BooleanSupplier stopped)throws InterruptedIOException{
        if(stopped.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("EPUB projection paused");
    }
    static NexusLargeEpubReader prepare(Context c,BookArchive book,int chapter,String url,int generation,
                                         String style,boolean fixed,boolean horizontal,BooleanSupplier stopped)throws Exception{
        File area=new File(c.getCacheDir(),"nexus-book-render");
        if(!area.isDirectory()&&!area.mkdirs()&&!area.isDirectory())throw new IOException("Reading projection unavailable");
        // Crash leftovers are temporary, never a retained offline edition.
        File[] old=area.listFiles();
        if(old!=null)for(File f:old)if(f.isFile()&&f.getName().startsWith("render-")&&
            System.currentTimeMillis()-f.lastModified()>24L*60*60*1000)f.delete();
        File file=File.createTempFile("render-",".xhtml",area);
        boolean success=false;
        try(InputStream input=book.chapterStream(chapter);FileOutputStream raw=new FileOutputStream(file)){
            XmlPullParser parser=android.util.Xml.newPullParser();
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true);
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false);
            parser.setInput(input,"UTF-8");
            XmlSerializer writer=android.util.Xml.newSerializer();
            OutputStream guarded=new FilterOutputStream(raw){
                long remaining=NexusPhoneBudget.INSTANCE.spendable(area);
                @Override public void write(byte[] bytes,int off,int count)throws IOException{
                    active(stopped);
                    if(count>remaining)throw new IOException("Insufficient reading projection space");
                    out.write(bytes,off,count);remaining-=count;
                }
                @Override public void write(int value)throws IOException{write(new byte[]{(byte)value},0,1);}
            };
            writer.setOutput(new BufferedOutputStream(guarded),"UTF-8");writer.startDocument("UTF-8",null);
            int excluded=0;boolean head=false,body=false;
            while(true){
                active(stopped);
                int event=parser.nextToken();
                if(event==XmlPullParser.END_DOCUMENT)break;
                if(event==XmlPullParser.DOCDECL){
                    String value=parser.getText();
                    if(value!=null&&(value.contains("[")||value.toUpperCase(Locale.ROOT).contains("ENTITY")))
                        throw new IOException("Unsupported EPUB entity declarations");
                    continue;
                }
                if(event==XmlPullParser.START_TAG){
                    String name=parser.getName(),local=name.toLowerCase(Locale.ROOT);
                    if(excluded>0){excluded++;continue;}
                    String refresh=parser.getAttributeValue("","http-equiv"),kind=parser.getAttributeValue("","name");
                    if(ACTIVE.contains(local)||local.equals("meta")&&
                        ("refresh".equalsIgnoreCase(refresh)||"content-security-policy".equalsIgnoreCase(refresh)||
                            !fixed&&"viewport".equalsIgnoreCase(kind))){
                        excluded=1;continue;
                    }
                    String ns=parser.getNamespace();if(ns==null)ns="";
                    for(int n=parser.getNamespaceCount(parser.getDepth()-1);n<parser.getNamespaceCount(parser.getDepth());n++){
                        String prefix=parser.getNamespacePrefix(n);writer.setPrefix(prefix==null?"":prefix,parser.getNamespaceUri(n));
                    }
                    writer.startTag(ns,name);
                    boolean styled=false;
                    for(int a=0;a<parser.getAttributeCount();a++){
                        String attribute=parser.getAttributeName(a),value=parser.getAttributeValue(a);
                        String attributeNs=parser.getAttributeNamespace(a);if(attributeNs==null)attributeNs="";
                        if(attribute.toLowerCase(Locale.ROOT).startsWith("on"))continue;
                        if(!fixed&&!horizontal&&attributeNs.isEmpty()&&attribute.equals("style")&&(local.equals("html")||local.equals("body"))){
                            value+=local.equals("html")?";overflow-x:hidden!important;overflow-y:auto!important;":";overflow:visible!important;";
                            styled=true;
                        }
                        writer.attribute(attributeNs,attribute,value);
                    }
                    if(!fixed&&!horizontal&&!styled&&(local.equals("html")||local.equals("body")))
                        writer.attribute("","style",local.equals("html")?"overflow-x:hidden!important;overflow-y:auto!important;":"overflow:visible!important;");
                    if(local.equals("head")){
                        head=true;
                        writer.startTag(ns,"meta").attribute("","http-equiv","Content-Security-Policy").attribute("","content",POLICY).endTag(ns,"meta");
                        if(!fixed)writer.startTag(ns,"meta").attribute("","name","viewport").attribute("","content","width=device-width, initial-scale=1").endTag(ns,"meta");
                    }
                    if(local.equals("body"))body=true;
                }else if(event==XmlPullParser.END_TAG){
                    if(excluded>0){excluded--;continue;}
                    String ns=parser.getNamespace()==null?"":parser.getNamespace();
                    if("head".equalsIgnoreCase(parser.getName())&&!style.isEmpty())writer.startTag(ns,"style").text(style).endTag(ns,"style");
                    writer.endTag(ns,parser.getName());
                }else if(excluded==0&&(event==XmlPullParser.TEXT||event==XmlPullParser.CDSECT||
                    event==XmlPullParser.ENTITY_REF||event==XmlPullParser.IGNORABLE_WHITESPACE)){
                    String value=parser.getText();
                    if(value==null)throw new IOException("Unresolved EPUB character entity");
                    writer.text(value);
                }
            }
            if(excluded!=0||!head||!body)throw new IOException("Incomplete passive XHTML reading projection");
            writer.endDocument();writer.flush();raw.getFD().sync();
            active(stopped);success=true;return new NexusLargeEpubReader(file,url,generation);
        }finally{if(!success)file.delete();}
    }
    WebResourceResponse response()throws IOException{
        Map<String,String> headers=new HashMap<>();
        headers.put("Content-Security-Policy",POLICY);headers.put("X-Content-Type-Options","nosniff");
        headers.put("Cache-Control","no-store");
        return new WebResourceResponse("text/html","UTF-8",200,"OK",headers,new FileInputStream(file));
    }
    @Override public void close(){file.delete();}
}
