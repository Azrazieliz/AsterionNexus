package com.openlocal.office.core;

import java.util.*;
import org.w3c.dom.*;

public final class XlsxSession {
  private static final String SS_NS="http://schemas.openxmlformats.org/spreadsheetml/2006/main";
  private static final String REL_NS="http://schemas.openxmlformats.org/officeDocument/2006/relationships";
  private final ZipPackage pkg;
  private final List<String> names=new ArrayList<>();
  private final List<String> paths=new ArrayList<>();
  private final List<Document> sheets=new ArrayList<>();
  private final List<String> shared=new ArrayList<>();
  private final List<Map<Long,Element>> cellIndex=new ArrayList<>();
  private final List<Integer> maxRows=new ArrayList<>();
  private final List<Integer> maxCols=new ArrayList<>();

  private XlsxSession(ZipPackage pkg){this.pkg=pkg;}

  public static XlsxSession open(byte[] bytes) throws Exception {
    ZipPackage p=ZipPackage.read(bytes); XlsxSession x=new XlsxSession(p); x.load(); return x;
  }

  private void load() throws Exception {
    byte[] ss=pkg.entries.get("xl/sharedStrings.xml");
    if(ss!=null){ Document d=XmlUtil.parse(ss); NodeList sis=d.getElementsByTagNameNS(SS_NS,"si"); for(int i=0;i<sis.getLength();i++){ Element si=(Element)sis.item(i); StringBuilder b=new StringBuilder(); NodeList ts=si.getElementsByTagNameNS(SS_NS,"t"); for(int j=0;j<ts.getLength();j++)b.append(ts.item(j).getTextContent()); shared.add(b.toString()); }}
    Document rel=XmlUtil.parse(pkg.get("xl/_rels/workbook.xml.rels"));
    Map<String,String> targets=new HashMap<>(); NodeList rs=rel.getElementsByTagNameNS("http://schemas.openxmlformats.org/package/2006/relationships","Relationship");
    for(int i=0;i<rs.getLength();i++){Element e=(Element)rs.item(i);targets.put(e.getAttribute("Id"),e.getAttribute("Target"));}
    Document wb=XmlUtil.parse(pkg.get("xl/workbook.xml")); NodeList sh=wb.getElementsByTagNameNS(SS_NS,"sheet");
    for(int i=0;i<sh.getLength();i++){
      Element e=(Element)sh.item(i); names.add(e.getAttribute("name")); String id=e.getAttributeNS(REL_NS,"id"); if(id.isEmpty())id=e.getAttribute("r:id");
      String target=targets.get(id); if(target==null)throw new IllegalArgumentException("Broken workbook relationship "+id); String path=target.startsWith("/")?target.substring(1):"xl/"+target; path=normalize(path); paths.add(path);
      Document sheet=XmlUtil.parse(pkg.get(path)); sheets.add(sheet); indexSheet(sheet);
    }
  }

  private void indexSheet(Document sheet) {
    Map<Long,Element> map=new HashMap<>(); int mr=0,mc=0;
    NodeList cs=sheet.getElementsByTagNameNS(SS_NS,"c");
    for(int i=0;i<cs.getLength();i++){
      Element c=(Element)cs.item(i); int[] rc=ref(c.getAttribute("r"));
      map.put(key(rc[0],rc[1]),c); mr=Math.max(mr,rc[0]+1); mc=Math.max(mc,rc[1]+1);
    }
    cellIndex.add(map); maxRows.add(mr); maxCols.add(mc);
  }

  public int sheetCount(){return names.size();}
  public String sheetName(int i){return names.get(i);}
  public int maxRow(int s){return maxRows.get(s);}
  public int maxCol(int s){return maxCols.get(s);}

  public static final class SearchHit {
    public final int sheet,row,col; public final String value;
    SearchHit(int sheet,int row,int col,String value){this.sheet=sheet;this.row=row;this.col=col;this.value=value;}
  }

  public List<SearchHit> search(String needle,int limit){
    String q=needle==null?"":needle.trim().toLowerCase(Locale.ROOT);
    int max=Math.max(1,limit); List<SearchHit> out=new ArrayList<>();
    if(q.isEmpty())return out;
    for(int s=0;s<cellIndex.size()&&out.size()<max;s++){
      for(Map.Entry<Long,Element> e:cellIndex.get(s).entrySet()){
        String v=editValue(e.getValue());
        if(v.toLowerCase(Locale.ROOT).contains(q)){
          long k=e.getKey(); out.add(new SearchHit(s,(int)(k>>>32),(int)k,v));
          if(out.size()>=max)break;
        }
      }
    }
    out.sort(Comparator.comparingInt((SearchHit h)->h.sheet).thenComparingInt(h->h.row).thenComparingInt(h->h.col));
    return out;
  }

  public String getDisplayValue(int s,int row,int col) { return displayValue(findCell(s,row,col)); }
  public String getEditValue(int s,int row,int col){return editValue(findCell(s,row,col));}

  private String editValue(Element c){if(c==null)return ""; Element f=XmlUtil.firstChild(c,"f"); return f!=null?"="+f.getTextContent():displayValue(c);}
  private String displayValue(Element c){
    if(c==null)return ""; Element f=XmlUtil.firstChild(c,"f"); String t=c.getAttribute("t");
    if("inlineStr".equals(t)){NodeList ts=c.getElementsByTagNameNS(SS_NS,"t");StringBuilder b=new StringBuilder();for(int i=0;i<ts.getLength();i++)b.append(ts.item(i).getTextContent());return b.toString();}
    String v=XmlUtil.text(c,"v"); if("s".equals(t)&&v!=null){try{int n=Integer.parseInt(v);return n>=0&&n<shared.size()?shared.get(n):v;}catch(Exception ignored){}}
    if(f!=null&&v==null)return "="+f.getTextContent(); return v==null?"":v;
  }

  public void setCell(int s,int row,int col,String input){ try { Element c=ensureCell(s,row,col); XmlUtil.removeChildrenByLocal(c,"f"); XmlUtil.removeChildrenByLocal(c,"v"); XmlUtil.removeChildrenByLocal(c,"is"); String v=input==null?"":input; if(v.startsWith("=")&&v.length()>1){c.removeAttribute("t");Element f=c.getOwnerDocument().createElementNS(SS_NS,"f");f.setTextContent(v.substring(1));c.appendChild(f);} else if(isNumber(v)){c.removeAttribute("t");Element ve=c.getOwnerDocument().createElementNS(SS_NS,"v");ve.setTextContent(v);c.appendChild(ve);} else {c.setAttribute("t","inlineStr");Element is=c.getOwnerDocument().createElementNS(SS_NS,"is");Element te=c.getOwnerDocument().createElementNS(SS_NS,"t");if(v.startsWith(" ")||v.endsWith(" "))te.setAttributeNS("http://www.w3.org/XML/1998/namespace","xml:space","preserve");te.setTextContent(v);is.appendChild(te);c.appendChild(is);} } catch(Exception e){ throw new IllegalArgumentException("Could not edit cell",e);} }

  public byte[] serialize() throws Exception { for(int i=0;i<sheets.size();i++)pkg.entries.put(paths.get(i),XmlUtil.bytes(sheets.get(i))); return pkg.write(); }

  private Element findCell(int s,int row,int col){return cellIndex.get(s).get(key(row,col));}
  private Element ensureCell(int s,int row,int col){
    Element existing=findCell(s,row,col); if(existing!=null)return existing;
    Document d=sheets.get(s); NodeList sd=d.getElementsByTagNameNS(SS_NS,"sheetData"); Element data=(Element)sd.item(0);
    if(data==null)throw new IllegalArgumentException("Worksheet has no sheetData");
    Element targetRow=null; Node insertBeforeRow=null;
    for(Node n=data.getFirstChild();n!=null;n=n.getNextSibling()){
      if(!(n instanceof Element)||!"row".equals(n.getLocalName()))continue;
      Element rr=(Element)n; int rrNum=parsePositiveInt(rr.getAttribute("r"));
      if(rrNum==row+1){targetRow=rr;break;}
      if(rrNum>row+1){insertBeforeRow=rr;break;}
    }
    if(targetRow==null){targetRow=d.createElementNS(SS_NS,"row");targetRow.setAttribute("r",Integer.toString(row+1));if(insertBeforeRow!=null)data.insertBefore(targetRow,insertBeforeRow);else data.appendChild(targetRow);}
    Element c=d.createElementNS(SS_NS,"c");c.setAttribute("r",cellRef(row,col));Node insertBeforeCell=null;
    for(Node n=targetRow.getFirstChild();n!=null;n=n.getNextSibling()){
      if(!(n instanceof Element)||!"c".equals(n.getLocalName()))continue;
      Element other=(Element)n;int[] rc=ref(other.getAttribute("r"));if(rc[1]>col){insertBeforeCell=other;break;}
    }
    if(insertBeforeCell!=null)targetRow.insertBefore(c,insertBeforeCell);else targetRow.appendChild(c);
    cellIndex.get(s).put(key(row,col),c); maxRows.set(s,Math.max(maxRows.get(s),row+1)); maxCols.set(s,Math.max(maxCols.get(s),col+1));
    return c;
  }
  private static long key(int row,int col){return (((long)row)<<32) ^ (col & 0xffffffffL);}
  private static int parsePositiveInt(String s){try{return Integer.parseInt(s);}catch(Exception e){return Integer.MAX_VALUE;}}
  private static boolean isNumber(String s){ if(s==null||s.isEmpty())return false; try{Double.parseDouble(s);return true;}catch(Exception e){return false;} }
  private static int[] ref(String r){int i=0,col=0;while(i<r.length()&&Character.isLetter(r.charAt(i))){col=col*26+(Character.toUpperCase(r.charAt(i))-'A'+1);i++;}int row=0;while(i<r.length()&&Character.isDigit(r.charAt(i))){row=row*10+(r.charAt(i)-'0');i++;}return new int[]{Math.max(0,row-1),Math.max(0,col-1)};}
  private static String cellRef(int row,int col){StringBuilder b=new StringBuilder();int c=col+1;while(c>0){int rem=(c-1)%26;b.append((char)('A'+rem));c=(c-1)/26;}return b.reverse().append(row+1).toString();}
  private static String normalize(String p){ArrayDeque<String> st=new ArrayDeque<>();for(String x:p.split("/")){if(x.isEmpty()||x.equals("."))continue;if(x.equals("..")){if(!st.isEmpty())st.removeLast();}else st.addLast(x);}return String.join("/",st);}
}
