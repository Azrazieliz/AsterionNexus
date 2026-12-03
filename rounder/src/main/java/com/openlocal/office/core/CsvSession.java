package com.openlocal.office.core;

import java.nio.charset.StandardCharsets;
import java.util.*;

public final class CsvSession {
  private final List<List<String>> rows;
  private CsvSession(List<List<String>> rows) { this.rows = rows; }

  public static CsvSession parse(byte[] bytes) {
    String s = new String(bytes, StandardCharsets.UTF_8);
    List<List<String>> out = new ArrayList<>();
    List<String> row = new ArrayList<>();
    StringBuilder field = new StringBuilder();
    boolean quoted = false;
    for (int i=0;i<s.length();i++) {
      char c=s.charAt(i);
      if (quoted) {
        if (c=='"') {
          if (i+1<s.length() && s.charAt(i+1)=='"') { field.append('"'); i++; }
          else quoted=false;
        } else field.append(c);
      } else {
        if (c=='"' && field.length()==0) quoted=true;
        else if (c==',') { row.add(field.toString()); field.setLength(0); }
        else if (c=='\r' || c=='\n') {
          if (c=='\r' && i+1<s.length() && s.charAt(i+1)=='\n') i++;
          row.add(field.toString()); field.setLength(0); out.add(row); row=new ArrayList<>();
        } else field.append(c);
      }
    }
    if (field.length()>0 || !row.isEmpty()) { row.add(field.toString()); out.add(row); }
    return new CsvSession(out);
  }

  public int rowCount(){ return rows.size(); }
  public int columnCount(){ int m=0; for(List<String> r:rows)m=Math.max(m,r.size()); return m; }
  public String get(int row,int col){ if(row<0||row>=rows.size())return ""; List<String> r=rows.get(row); return col<0||col>=r.size()?"":r.get(col); }
  public void set(int row,int col,String value){ while(rows.size()<=row)rows.add(new ArrayList<>()); List<String> r=rows.get(row); while(r.size()<=col)r.add(""); r.set(col,value==null?"":value); }
  public byte[] serialize(){
    StringBuilder out=new StringBuilder();
    for(int r=0;r<rows.size();r++){
      List<String> row=rows.get(r);
      for(int c=0;c<row.size();c++){ if(c>0)out.append(','); appendField(out,row.get(c)); }
      if(r+1<rows.size())out.append("\r\n");
    }
    return out.toString().getBytes(StandardCharsets.UTF_8);
  }
  private static void appendField(StringBuilder b,String v){
    boolean q=v.indexOf(',')>=0||v.indexOf('"')>=0||v.indexOf('\n')>=0||v.indexOf('\r')>=0;
    if(!q){b.append(v);return;} b.append('"'); for(int i=0;i<v.length();i++){char c=v.charAt(i);if(c=='"')b.append("\"\"");else b.append(c);} b.append('"');
  }
}
