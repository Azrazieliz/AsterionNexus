package com.openlocal.office.core;

import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Cell;
import org.junit.Test;
import static org.junit.Assert.*;
import java.io.*;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

public class LegacyOfficeSpreadsheetTest {
    record Row(String sheet,int row,int column,String value,String formula){}
    @Test public void actualBiffWorkbookPreservesSparseCoordinatesMultilineValuesAndStoredFormulaResult()throws Exception{
        File fixture=Files.createTempFile("native-xls-",".xls").toFile();
        try{
            try(HSSFWorkbook w=new HSSFWorkbook()){
                var sheet=w.createSheet("Measurements");var first=sheet.createRow(0);
                first.createCell(0).setCellValue(10);first.createCell(1).setCellValue(20);
                Cell formula=first.createCell(2);formula.setCellFormula("A1+B1");
                // Calculate the stored result once for this disposable fixture,
                // then change its precedent. The production reader must show
                // the retained cached result, not execute the formula anew.
                w.getCreationHelper().createFormulaEvaluator().evaluateFormulaCell(formula);
                first.getCell(0).setCellValue(90);
                sheet.createRow(59_999).createCell(255).setCellValue("Line one\nLine two");
                w.createSheet("Empty");var hidden=w.createSheet("Reference");hidden.createRow(4).createCell(7).setCellValue("Held");
                w.setSheetHidden(2,true);
                try(FileOutputStream out=new FileOutputStream(fixture)){w.write(out);}
            }
            var sheets=new ArrayList<String>();var rows=new ArrayList<Row>();
            String hash=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(fixture.toPath())));
            LegacyOfficeReader.projectSpreadsheet(fixture,new LegacyOfficeReader.SpreadsheetSink(){
                String current;
                @Override public void sheet(String name){current=name;sheets.add(name);}
                @Override public void cell(int r,int c,String value,String formula){rows.add(new Row(current,r,c,value,formula));}
            });
            assertEquals(List.of("Measurements","Empty","Reference (hidden)"),sheets);
            assertTrue(rows.contains(new Row("Measurements",1,1,"90","")));
            assertTrue(rows.contains(new Row("Measurements",1,3,"30","A1+B1")));
            assertTrue(rows.contains(new Row("Measurements",60000,256,"Line one\nLine two","")));
            assertTrue(rows.contains(new Row("Reference (hidden)",5,8,"Held","")));
            assertEquals(5,rows.size());
            assertEquals(hash,java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(fixture.toPath()))));
        }finally{fixture.delete();}
    }
}
