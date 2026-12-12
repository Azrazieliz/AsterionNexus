package com.openlocal.office.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.Test;
import static org.junit.Assert.*;

/** Synthetic selectors and metadata only. No account, device or cloud request. */
public final class FgIndexedDocumentTest {
    private static final String SCOPE="270ba1b0-70ec-4d19-8fd5-d64262ee0461";
    private static final String OTHER="c31934dd-1a17-4cb0-a305-452024ab11b9";
    private static final String ROOT="/Apps/Koikatsu";
    private static final String PATH=ROOT+"/cards/青 01.png";
    private static final String MD5="0123456789abcdef0123456789abcdef";
    private static String encoded(String path){
        return Base64.getUrlEncoder().withoutPadding().encodeToString(path.getBytes(StandardCharsets.UTF_8));
    }
    private static String id(String scope,String path){
        return "tb4:"+(scope==null?"":scope+":")+encoded(path)+".456."+MD5;
    }
    private static void invalid(String id){
        try{FgIndexedDocument.parse(id);fail("Malformed selector admitted");}
        catch(IOException expected){}
    }
    @Test public void acceptsOnlyMatchingGrantedTrees()throws Exception{
        FgIndexedDocument scoped=FgIndexedDocument.parse(id(SCOPE,PATH));
        String folder="tb3:"+SCOPE+":"+encoded(ROOT)+".-1";
        assertTrue(scoped.matchesTree(folder));
        assertFalse(scoped.matchesTree(folder.replace(SCOPE,OTHER)));
        assertFalse(scoped.matchesTree("tb:"+ROOT));
        assertFalse(scoped.matchesTree(folder.replace(".-1",".8")));
        FgIndexedDocument legacy=FgIndexedDocument.parse(id(null,PATH));
        assertTrue(legacy.matchesTree("tb:"+ROOT));
        assertFalse(legacy.matchesTree(folder));
        assertFalse(legacy.matchesTree("tb:/"));
        assertEquals(PATH,scoped.path);
        assertEquals(456L,scoped.size);
    }
    @Test public void rejectsMalformedOrNonCanonicalSelectors(){
        String base=id(SCOPE,PATH);
        for(String bad:new String[]{"",null,"tb3:"+SCOPE+":"+encoded(PATH)+".456",
            base.replace(SCOPE,"------------------------------------"),base.replace(".456.",".0456."),
            base.replace(".456.",".0."),base.replace(".456.",".99999999999999999999999999."),
            base.replace(MD5,""),base.replace(MD5,MD5.toUpperCase(java.util.Locale.ROOT)),
            base.replace(encoded(PATH),"_w"),base.replace(encoded(PATH),encoded(PATH)+"="),
            base+"x",id(null,ROOT+"-other/a"),id(null,ROOT+"/../x"),id(null,ROOT+"/./x"),
            id(null,ROOT+"//x"),id(null,ROOT+"/a\\b"),id(null,ROOT+"/\nx"),id(null,ROOT+"/")})
            invalid(bad);
    }
    @Test public void renewableMetadataMustMatchEveryPin()throws Exception{
        FgIndexedDocument selected=FgIndexedDocument.parse(id(SCOPE,PATH));
        for(int pass=0;pass<2;pass++){
            for(String[] changed:new String[][]{
                {OTHER,PATH,"9","456","1700000000",MD5}, {SCOPE,PATH+"x","9","456","1700000000",MD5},
                {SCOPE,PATH,"9","455","1700000000",MD5}, {SCOPE,PATH,"9","456","0",MD5},
                {SCOPE,PATH,"0","456","1700000000",MD5}, {SCOPE,PATH,"9","456","1700000000",""},
                {SCOPE,PATH,"9","456","1700000000","1123456789abcdef0123456789abcdef"}}){
                try{selected.requireMatching(changed[0],changed[1],changed[2],changed[3],changed[4],changed[5]);fail();}
                catch(IOException expected){}
            }
            selected.requireMatching(SCOPE,PATH,"9","456","1700000000",MD5);
        }
        try{selected.requireMatching(SCOPE,PATH,"10","456","1700000000",MD5);fail();}catch(IOException expected){}
        try{selected.requireMatching(SCOPE,PATH,"9","456","1700000001",MD5);fail();}catch(IOException expected){}
        FgIndexedDocument legacy=FgIndexedDocument.parse(id(null,PATH));
        legacy.requireMatching(SCOPE,PATH,"9","456","1700000000",MD5);
        try{legacy.requireMatching(OTHER,PATH,"9","456","1700000000",MD5);fail();}catch(IOException expected){}
    }
    @Test public void freshnessRejectsMissingExpiredAndFuturePages(){
        assertFalse(FgIndexedDocument.fresh(0,1000,500));
        assertFalse(FgIndexedDocument.fresh(499,1000,500));
        assertFalse(FgIndexedDocument.fresh(1001,1000,500));
        assertTrue(FgIndexedDocument.fresh(500,1000,500));
        assertTrue(FgIndexedDocument.fresh(1000,1000,500));
    }
}
