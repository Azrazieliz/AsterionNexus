package com.asterion.nexus;

import org.junit.Test;
import java.io.IOException;
import static org.junit.Assert.*;

public class NexusSpreadsheetCitationTest {
    private static NexusSpreadsheetTextIndex.Match cell(String sheet,long row,long column,String field,int part,long start,int points,String displayed){
        return new NexusSpreadsheetTextIndex.Match(new NexusSpreadsheetTextIndex.Cell(1,sheet,row,column,field,part,start,points,NexusOriginalStore.sourceKey(displayed)),null);
    }
    @Test public void sameOrdinalReboundToDifferentCellIsRejectedEvenWithSameText()throws Exception{
        var original=cell("Accounts",8,3,"value",0,1,2,"42");
        assertSame(original,NexusSpreadsheetTextIndex.cited(original,"Accounts · C8","42",0,2));
        var changed=cell("Accounts",9,3,"value",0,1,2,"42");
        assertThrows(IOException.class,()->NexusSpreadsheetTextIndex.cited(changed,"Accounts · C8","42",0,2));
        var replaced=cell("Accounts",8,3,"value",0,1,2,"43");
        assertThrows(IOException.class,()->NexusSpreadsheetTextIndex.cited(replaced,"Accounts · C8","42",0,2));
    }
    @Test public void multipartUnicodeCitationMustMatchLiveSubstringNotJustIndexOrdinal()throws Exception{
        var original=cell("Ledger",5000,27,"value",3,100,4,"A🦉BC");
        assertEquals(99,original.first().displayStart());assertEquals(4,original.first().displayPoints());
        assertSame(original,NexusSpreadsheetTextIndex.cited(original,"Ledger · AA5000","🦉B",100,102));
        NexusSpreadsheetTextIndex.verifyCitedText(original,"A🦉BC","🦉B",100,102);
        assertThrows(IOException.class,()->NexusSpreadsheetTextIndex.verifyCitedText(original,"A🦉BC","🦉C",100,102));
        assertThrows(IOException.class,()->NexusSpreadsheetTextIndex.verifyCitedText(original,"A🦉BD","🦉B",100,102));
        assertThrows(IOException.class,()->NexusSpreadsheetTextIndex.cited(original,"Ledger · AA5000","🦉B",0,2));
    }
    @Test public void displayedFormulaPrefixHasExactFirstAndContinuationAddresses()throws Exception{
        var first=cell("Sheet",1,1,"formula",0,1,4,"=A1+🦉");
        assertEquals(0,first.first().displayStart());assertEquals(5,first.first().displayPoints());
        NexusSpreadsheetTextIndex.cited(first,"Sheet · A1 · stored formula","A1",1,3);
        NexusSpreadsheetTextIndex.verifyCitedText(first,"=A1+🦉","A1",1,3);
        assertThrows(IOException.class,()->NexusSpreadsheetTextIndex.cited(first,"Sheet · A1","A1",1,3));
        var next=cell("Sheet",1,1,"formula",1,5,2,"B2");
        assertEquals(5,next.first().displayStart());assertEquals(2,next.first().displayPoints());
        NexusSpreadsheetTextIndex.cited(next,"Sheet · A1 · stored formula","B2",5,7);
        NexusSpreadsheetTextIndex.verifyCitedText(next,"B2","B2",5,7);
    }
}
