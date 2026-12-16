package com.openlocal.office.core;

import static org.junit.Assert.*;
import org.junit.Test;

public class FgProviderWriteTokenTest {
    @Test public void publisherAndFolderWritesParseTheSameExactOpaqueToken(){
        String token="v1.ABC123+xyz=a";
        assertEquals(token,FgProviderWriteToken.extract("window.jsToken = '"+token+"';",12));
        assertEquals(token,FgProviderWriteToken.extract("{\"jsToken\":\""+token+"\"}",8));
        assertEquals(token,FgProviderWriteToken.extract("fn%28%22v1.ABC123+xyz%3Da%22%29",8));
        assertEquals("abcdEF12",FgProviderWriteToken.extract("\"jsToken\": \"abcdEF12\"",8));
        assertEquals("",FgProviderWriteToken.extract("\"jsToken\": \"abcdEF12\"",12));
    }
    @Test public void nonTokenOrUnboundedTextCannotSupplyWriteBootstrap(){
        assertEquals("",FgProviderWriteToken.extract("notjsToken = 'abcDEF123456'",8));
        assertEquals("",FgProviderWriteToken.extract("fn%28%22abc%0D%0ADEF123456%22%29",8));
        assertEquals("",FgProviderWriteToken.extract("window.jsToken = '"+ "a".repeat(1025)+"';",8));
        assertEquals("",FgProviderWriteToken.extract("window.jsToken = 'abc DEF123456';",8));
    }
}
