package com.openlocal.office.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.Test;
import static org.junit.Assert.*;

/** In-memory cases only. A selector must never open or validate an account. */
public final class FgIndexedWindowsTest {
    private static final String ACCOUNT="270ba1b0-70ec-4d19-8fd5-d64262ee0461";
    private static final String OTHER="c31934dd-1a17-4cb0-a305-452024ab11b9";
    private static final String FILE="/Apps/Koikatsu/folder/test.zip";
    private static final String HASH="0123456789abcdef0123456789abcdef";
    private static FgIndexedDocument selected(String account,String object,String stamp)throws Exception{
        String path=Base64.getUrlEncoder().withoutPadding().encodeToString(FILE.getBytes(StandardCharsets.UTF_8));
        FgIndexedDocument id=FgIndexedDocument.parse("tb4:"+path+".51."+HASH);
        if(account!=null)id.requireMatching(account,FILE,object,"51",stamp,HASH);
        return id;
    }
    private static final FgIndexedWindows.Range UNEXPECTED=(p,n)->{throw new AssertionError("Unexpected fetch");};

    @Test public void oldOpenReaderCannotPoisonRenewedAccountWindow()throws Exception{
        FgIndexedWindows pool=new FgIndexedWindows(128);
        String before=FgCloudReaderAuthority.witness(ACCOUNT,"first-synthetic-seal","iv-1",true);
        String after=FgCloudReaderAuthority.witness(ACCOUNT,"second-synthetic-seal","iv-2",true);
        byte[] out=new byte[1];
        try(FgIndexedWindows.Lease old=pool.join(selected(ACCOUNT,"80","999"),before)){
            old.acceptValidator("one:443","\"old\"");
            old.copy(0,16,out,0,1,()->{},(p,n)->{byte[] bytes=new byte[n];bytes[0]=42;return bytes;});
            assertEquals(42,out[0]);
            try(FgIndexedWindows.Lease renewed=pool.join(selected(ACCOUNT,"80","999"),after)){
                assertNull(renewed.condition("one:443"));
                renewed.copy(0,16,out,0,1,()->{},(p,n)->new byte[n]);
                assertEquals(0,out[0]);
                old.invalidate();
                try{old.copy(0,16,out,0,1,()->{},UNEXPECTED);fail();}catch(IOException expected){}
                try(FgIndexedWindows.Lease same=pool.join(selected(ACCOUNT,"80","999"),after)){
                    assertEquals(1,same.copy(0,16,out,0,1,()->{},UNEXPECTED));
                    try{same.copy(0,16,out,0,1,()->{throw new IOException("Revoked");},UNEXPECTED);fail();}
                    catch(IOException expected){}
                }
            }
            try(FgIndexedWindows.Lease reopened=pool.join(selected(ACCOUNT,"80","999"),after)){
                assertNull(reopened.condition("one:443"));
            }
            try{pool.join(selected(ACCOUNT,"80","999")," ");fail();}catch(IOException expected){}
        }
    }

    @Test public void onlyActiveMatchingAccountObjectAndMtimeShareBytes()throws Exception{
        FgIndexedWindows pool=new FgIndexedWindows(128);
        try{pool.join(selected(null,"80","999"));fail();}catch(IOException expected){}
        FgIndexedWindows.Range fetch=(p,n)->{
            assertEquals(16,p);
            assertEquals(16,n);
            byte[] result=new byte[n];
            result[3]=9;
            return result;
        };
        byte[] target=new byte[4];
        try(FgIndexedWindows.Lease a=pool.join(selected(ACCOUNT,"80","999"));
            FgIndexedWindows.Lease b=pool.join(selected(ACCOUNT,"80","999"))){
            assertEquals(4,a.copy(19,16,target,0,4,()->{},fetch));
            assertEquals(9,target[0]);
            target[0]=0;
            a.close();
            assertEquals(3,b.copy(19,16,target,1,3,()->{},UNEXPECTED));
            assertEquals(9,target[1]);
            try{b.copy(19,16,target,0,2,()->{throw new IOException("Revoked");},UNEXPECTED);fail();}
            catch(IOException expected){}
            for(FgIndexedDocument distinct:new FgIndexedDocument[]{selected(OTHER,"80","999"),
                selected(ACCOUNT,"81","999"),selected(ACCOUNT,"80","1000")}){
                try(FgIndexedWindows.Lease c=pool.join(distinct)){
                    c.copy(19,16,target,0,1,()->{},(p,n)->new byte[n]);
                    assertEquals(0,target[0]);
                }
            }
        }
        try(FgIndexedWindows.Lease reopened=pool.join(selected(ACCOUNT,"80","999"))){
            reopened.copy(19,16,target,0,1,()->{},(p,n)->new byte[n]);
            assertEquals(0,target[0]);
        }
    }

    @Test public void validatorCannotEscapeOriginOrChangeOnRenewal()throws Exception{
        for(String next:new String[]{null,"W/\"a\"","\"b\"","\"a\"\r\nBad: injected"}){
            FgIndexedWindows pool=new FgIndexedWindows(64);
            try(FgIndexedWindows.Lease a=pool.join(selected(ACCOUNT,"80","999"));
                FgIndexedWindows.Lease b=pool.join(selected(ACCOUNT,"80","999"))){
                a.acceptValidator("one:443","\"a\"");
                assertEquals("\"a\"",b.condition("one:443"));
                assertNull(b.condition("two:443"));
                b.acceptValidator("two:443","\"a\"");
                try{a.acceptValidator("two:443",next);fail();}catch(IOException expected){}
                try{b.condition("two:443");fail();}catch(IOException expected){}
            }
        }
    }

    @Test public void boundariesTailAndFailedFetchDoNotPoisonLaterReads()throws Exception{
        FgIndexedWindows pool=new FgIndexedWindows(16);
        byte[] target=new byte[8];
        try(FgIndexedWindows.Lease a=pool.join(selected(ACCOUNT,"80","999"))){
            try{a.copy(15,16,target,0,8,()->{},(p,n)->new byte[n-1]);fail();}catch(IOException expected){}
            assertEquals(1,a.copy(15,16,target,0,8,()->{},(p,n)->new byte[n]));
            assertEquals(2,a.copy(49,16,target,0,8,()->{},(p,n)->{
                assertEquals(48,p);assertEquals(3,n);return new byte[n];
            }));
            target[0]=0;
            a.copy(15,16,target,0,1,()->{},(p,n)->{byte[] result=new byte[n];result[15]=7;return result;});
            assertEquals(7,target[0]);
        }
    }
}
