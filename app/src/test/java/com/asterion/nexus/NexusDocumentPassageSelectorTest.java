package com.asterion.nexus;
import java.io.*;
import org.junit.Test;
import static org.junit.Assert.*;
public class NexusDocumentPassageSelectorTest {
    @Test public void actualLongUnicodeSourceWindowsPreserveEveryCharacter()throws Exception{
        String literal="a".repeat(16_383)+"😀"+"学校"+"b".repeat(35_000);
        File fixture=File.createTempFile("passage-",".utf16");
        try(RandomAccessFile f=new RandomAccessFile(fixture,"rw")){
            f.writeChars(literal);StringBuilder read=new StringBuilder();long at=0;
            while(at<literal.length()){
                var window=NexusDocumentPassageSelector.window(f,at);assertEquals(at,window.start());assertTrue(window.end()>at);
                assertFalse(Character.isHighSurrogate(window.text().charAt(window.text().length()-1)));
                read.append(window.text());at=window.end();
            }
            assertEquals(literal,read.toString());
            var middle=NexusDocumentPassageSelector.window(f,16_384);
            assertEquals(16_383,middle.start());assertTrue(middle.text().startsWith("😀"));
        }finally{fixture.delete();}
    }
}
