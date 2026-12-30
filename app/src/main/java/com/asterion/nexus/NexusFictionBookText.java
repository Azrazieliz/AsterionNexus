package com.asterion.nexus;

import java.io.*;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.*;
import org.xml.sax.ext.DefaultHandler2;

/** Ordered passive FictionBook 2 prose, not arbitrary XML or a conversion to
 * another edition. SAX emits bounded character chunks, including very long
 * paragraphs and embedded base64; the latter is deliberately not retained. */
final class NexusFictionBookText {
    private static final String NS="http://www.gribuser.ru/xml/fictionbook/2.0";
    interface Sink { void append(String text)throws IOException; }
    private NexusFictionBookText(){}
    static void project(InputStream input,Sink sink)throws Exception{
        SAXParserFactory factory=SAXParserFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities",false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities",false);
        XMLReader parser=factory.newSAXParser().getXMLReader();
        // Android's parser and JVM SAX implementations support lexical
        // callbacks. Require them: disabling external entities alone does
        // not prohibit an internal entity expansion declaration.
        Handler handler=new Handler(sink);
        parser.setProperty("http://xml.org/sax/properties/lexical-handler",handler);
        parser.setContentHandler(handler);
        parser.setErrorHandler(handler);
        parser.setEntityResolver(handler);
        parser.setDTDHandler(handler);
        // Do not let parser ownership close the exact source before its
        // caller independently checks byte extent, digest and actual EOF.
        parser.parse(new InputSource(new FilterInputStream(input){
            @Override public void close(){}
        }));
        if(!handler.root||handler.depth!=0||handler.bodies==0||!handler.visible)
            throw new IOException("No complete readable FictionBook body");
    }
    private static final class Handler extends DefaultHandler2 {
        final Sink sink;
        int depth,bodyDepth,paragraphDepth,ignoredDepth,bodies;
        boolean root,visible,lineHasText,space;
        Handler(Sink sink){this.sink=sink;}
        private void active()throws SAXException{
            if(Thread.currentThread().isInterrupted())throw new SAXException(new InterruptedIOException("FictionBook read cancelled"));
        }
        private void emit(String value)throws SAXException{
            if(value.isEmpty())return;
            try{sink.append(value);}catch(IOException failure){throw new SAXException(failure);}
        }
        private void line(int extent)throws SAXException{
            if(lineHasText){emit(extent==2?"\n\n":"\n");lineHasText=false;}
            space=false;
        }
        @Override public void startDTD(String name,String publicId,String systemId)throws SAXException{
            throw new SAXException("FictionBook DTD prohibited");
        }
        @Override public InputSource resolveEntity(String name,String publicId,String baseURI,String systemId)throws SAXException{
            throw new SAXException("External FictionBook resource prohibited");
        }
        @Override public InputSource resolveEntity(String publicId,String systemId)throws SAXException{
            throw new SAXException("External FictionBook resource prohibited");
        }
        @Override public void skippedEntity(String name)throws SAXException{throw new SAXException("Unresolved FictionBook entity");}
        @Override public void error(SAXParseException e)throws SAXException{throw e;}
        @Override public void fatalError(SAXParseException e)throws SAXException{throw e;}
        @Override public void startElement(String uri,String name,String q,Attributes a)throws SAXException{
            active();depth=Math.incrementExact(depth);
            if(depth==1){
                if(!NS.equals(uri)||!"FictionBook".equals(name))throw new SAXException("Not FictionBook 2 XML");
                root=true;return;
            }
            if(depth==2&&NS.equals(uri)&&"body".equals(name)){
                if(bodyDepth!=0)throw new SAXException("Nested FictionBook body");
                bodyDepth=depth;bodies=Math.incrementExact(bodies);return;
            }
            if(bodyDepth==0||ignoredDepth!=0)return;
            if(!NS.equals(uri)){
                // Inline foreign markup is not interpreted/executed. Retain
                // its literal character data only when within prose.
                return;
            }
            if("binary".equals(name)||"image".equals(name)){
                ignoredDepth=depth;
                // Images are not decoded as part of a text projection. A
                // declared alternate caption is still part of readable prose.
                if("image".equals(name)){
                    String alt=a.getValue("alt");if(alt!=null&&!alt.isBlank()){
                        if(paragraphDepth==0){line(1);emit(alt);emit("\n");visible=true;}
                        else content(alt.toCharArray(),0,alt.length());
                    }
                }
                return;
            }
            if("empty-line".equals(name)){line(1);emit("\n");return;}
            if("p".equals(name)||"v".equals(name)||"subtitle".equals(name)||"text-author".equals(name)
                    ||"td".equals(name)||"th".equals(name)||"date".equals(name)){
                if(paragraphDepth==0){line(1);paragraphDepth=depth;}
                else if("p".equals(name)||"v".equals(name))line(1);
            }
        }
        private void content(char[] ch,int start,int length)throws SAXException{
            active();StringBuilder chunk=new StringBuilder(Math.min(length,8192));
            for(int i=start,end=Math.addExact(start,length);i<end;i++){
                char c=ch[i];
                if(c==' '||c=='\t'||c=='\r'||c=='\n'){if(lineHasText)space=true;continue;}
                if(space){chunk.append(' ');space=false;}
                chunk.append(c);visible=true;lineHasText=true;
                if(chunk.length()>=8192){emit(chunk.toString());chunk.setLength(0);}
            }
            emit(chunk.toString());
        }
        @Override public void characters(char[] ch,int start,int length)throws SAXException{
            if(bodyDepth!=0&&ignoredDepth==0){
                if(paragraphDepth!=0)content(ch,start,length);
                else for(int i=start;i<start+length;i++)
                    if(!Character.isWhitespace(ch[i]))throw new SAXException("Unsupported uncontained FictionBook body text");
            }
        }
        @Override public void endElement(String uri,String name,String q)throws SAXException{
            active();
            if(ignoredDepth==depth)ignoredDepth=0;
            else if(bodyDepth!=0&&ignoredDepth==0){
                if(paragraphDepth==depth){
                    line("v".equals(name)||"td".equals(name)||"th".equals(name)?1:2);paragraphDepth=0;
                }
                if(bodyDepth==depth){line(2);bodyDepth=0;}
            }
            depth--;
        }
    }
}
