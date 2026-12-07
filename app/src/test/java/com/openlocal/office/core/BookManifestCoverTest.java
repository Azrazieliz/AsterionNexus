package com.openlocal.office.core;

import org.junit.Test;
import static org.junit.Assert.*;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

public class BookManifestCoverTest {
    private org.w3c.dom.Document xml(String body)throws Exception{
        DocumentBuilderFactory f=DocumentBuilderFactory.newInstance();f.setNamespaceAware(true);
        return f.newDocumentBuilder().parse(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
    }
    @Test public void declaredCoverWinsOverEarlierIllustration()throws Exception{
        String body="<package xmlns='http://www.idpf.org/2007/opf'><manifest>"
            +"<item id='first' href='a.jpg'/><item id='cover' href='../art/real.jpg' properties='cover-image'/>"
            +"</manifest></package>";
        assertEquals("art/real.jpg",BookArchive.manifestCover(xml(body),"OPS/book.opf",name->true));
    }
    @Test public void epub2ManifestIdAndMissingEntry()throws Exception{
        String body="<package xmlns='http://www.idpf.org/2007/opf'><metadata><meta name='cover' content='c'/></metadata>"
            +"<manifest><item id='c' href='images/cover.png'/></manifest></package>";
        assertEquals("OPS/images/cover.png",BookArchive.manifestCover(xml(body),"OPS/book.opf",name->true));
        assertNull(BookArchive.manifestCover(xml(body),"OPS/book.opf",name->false));
    }
}
