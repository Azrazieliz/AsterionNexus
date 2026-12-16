package com.asterion.nexus;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import static org.junit.Assert.*;

public class NexusPlainCursorTest {
    private static final int PAGE=NexusBookIndex.PLAIN_PAGE;

    @Test public void resumeSeeksToVerifiedPreviousUtf8SectionAndRestoresSplitPair()throws Exception{
        String first="a".repeat(PAGE),last="漢".repeat(PAGE-1);
        byte[] book=(first+last+"😀end").getBytes(StandardCharsets.UTF_8);
        NexusPlainCursor cursor=NexusPlainCursor.START.advance(first,book.length).advance(last,book.length);
        assertEquals(2L*PAGE-1,cursor.units());
        assertEquals(PAGE+3L*(PAGE-1),cursor.bytes());
        var source=new ByteArrayInputStream(book){
            long skipped;
            @Override public long skip(long n){long used=super.skip(n);skipped+=used;return used;}
        };
        cursor.resume(source,last,new AtomicBoolean());
        assertEquals(PAGE,source.skipped);
        var reader=new InputStreamReader(source,StandardCharsets.UTF_8);
        char carry=cursor.carry(reader,book.length);
        StringBuilder rest=new StringBuilder();
        for(int ch;(ch=reader.read())>=0;)rest.append((char)ch);
        var page=NexusBookIndex.plainSplit(rest.toString().toCharArray(),rest.length(),carry);
        assertEquals("😀end",page.text());
        cursor.advance(page.text(),book.length).requireEnd(book.length);
        assertThrows(NexusPlainCursor.Mismatch.class,()->cursor.requireEnd(book.length));
        assertFalse(Arrays.equals(cursor.stamp("book",1,book.length,last),cursor.stamp("book",2,book.length,last)));
    }

    @Test public void noChangedTruncatedOrCancelledSeamCanContinue()throws Exception{
        var cursor=new NexusPlainCursor(2,2L*PAGE,2L*PAGE);
        String last="z".repeat(PAGE);
        byte[] book=("a".repeat(PAGE)+last).getBytes(StandardCharsets.UTF_8);
        var sequential=new ByteArrayInputStream(book){
            @Override public long skip(long n){return 0;}
        };
        cursor.resume(sequential,last,new AtomicBoolean());
        assertEquals(-1,sequential.read());
        assertThrows(InterruptedIOException.class,
            ()->cursor.resume(new ByteArrayInputStream(book),last,new AtomicBoolean(true)));
        assertThrows(EOFException.class,
            ()->cursor.resume(new ByteArrayInputStream(book,0,book.length-1),last,new AtomicBoolean()));
        book[PAGE+2]='q';
        assertThrows(NexusPlainCursor.Mismatch.class,
            ()->cursor.resume(new ByteArrayInputStream(book),last,new AtomicBoolean()));
    }

    @Test public void completeTextBeyondLegacyChapterCountAndSignedByteOffset()throws Exception{
        long offset=70_000L*PAGE;
        var previous=new NexusPlainCursor(70_000,offset,offset);
        var end=previous.advance("終",offset+3);
        assertEquals(70_001,end.pages());
        end.requireEnd(offset+3);
        assertThrows(NexusPlainCursor.Mismatch.class,()->previous.advance("終",offset+2));
    }
}
