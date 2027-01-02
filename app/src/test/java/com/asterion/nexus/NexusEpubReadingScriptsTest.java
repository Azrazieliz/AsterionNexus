package com.asterion.nexus;

import java.io.StringReader;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;
import org.junit.Test;
import static org.junit.Assert.*;

public class NexusEpubReadingScriptsTest {
    private static String streamed(String source)throws Exception {
        NexusEpubReadingScripts.Stream stream=new NexusEpubReadingScripts.Stream();
        SAXParserFactory factory=SAXParserFactory.newInstance();factory.setNamespaceAware(true);
        factory.newSAXParser().parse(new InputSource(new StringReader(source)),new DefaultHandler(){
            public void startElement(String uri,String local,String q,Attributes attrs){
                if(stream.start(local))for(int i=0;i<attrs.getLength();i++)
                    stream.attribute(local,attrs.getURI(i),attrs.getLocalName(i),attrs.getValue(i),attrs.getValue("type"),attrs.getValue("name"));
            }
            public void endElement(String uri,String local,String q){stream.end(local);}
            public void characters(char[] ch,int start,int length)throws SAXException{
                try{stream.text(new String(ch,start,length));}catch(java.io.IOException e){throw new SAXException(e);}
            }
        });
        return stream.finish();
    }
    @Test public void actualMarkupOnlyReadableImageAttributeTriggersLanguageEvidence()throws Exception {
        String html="<html xmlns='http://www.w3.org/1999/xhtml'><head><title>Illustration</title></head><body>Original English text<img src='画像.png' alt='あ' title='𠮷'/><input type='submit' value='한'/><script>ア</script><pre>ア</pre><ruby>English<rt>ア</rt></ruby></body></html>";
        String dom=NexusEpubReadingScripts.dom(html,new AtomicBoolean());
        assertEquals("あ𠮷한",dom);assertEquals(dom,streamed(html));
    }
    @Test public void pathsAndExcludedCodeDoNotEstablishForeignEdition()throws Exception {
        String html="<html><head><style>日本語</style></head><body><img src='韓国.png' data-note='한'/><code title='あ'>漢</code><a href='𠮷.html'>English</a></body></html>";
        assertEquals("",NexusEpubReadingScripts.dom(html,new AtomicBoolean()));assertEquals("",streamed(html));
    }
    @Test public void repeatedAttributesAndLargeBodyRetainAllScripts()throws Exception {
        String html="<html><head><meta name='description' content='あ'/></head><body>"+"English narrative. ".repeat(150000)+"<img aria-label='한' alt='漢'/></body></html>";
        String a=NexusEpubReadingScripts.dom(html,new AtomicBoolean());
        assertEquals("あ한漢",a);assertEquals(a,streamed(html));
    }
    @Test public void noFalseEvidenceFromInterruptedOrEntityBearingMarkup()throws Exception {
        try{NexusEpubReadingScripts.dom("<html><body>漢</body></html>",new AtomicBoolean(true));fail();}catch(java.util.concurrent.CancellationException expected){}
        try{NexusEpubReadingScripts.dom("<!DOCTYPE html [<!ENTITY x '漢'>]><html>&x;</html>",new AtomicBoolean());fail();}catch(java.io.IOException expected){}
    }
}
