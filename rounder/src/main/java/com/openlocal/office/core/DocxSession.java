package com.openlocal.office.core;

import java.util.*;
import org.w3c.dom.*;

public final class DocxSession {
  private static final String W="http://schemas.openxmlformats.org/wordprocessingml/2006/main";
  private final ZipPackage pkg;
  private final Document document;
  private final List<Element> paragraphs=new ArrayList<>();
  private DocxSession(ZipPackage pkg,Document document){this.pkg=pkg;this.document=document;NodeList ps=document.getElementsByTagNameNS(W,"p");for(int i=0;i<ps.getLength();i++)paragraphs.add((Element)ps.item(i));}
  public static DocxSession open(byte[] bytes)throws Exception{ZipPackage p=ZipPackage.read(bytes);return new DocxSession(p,XmlUtil.parse(p.get("word/document.xml")));}
  public int paragraphCount(){return paragraphs.size();}
  public String paragraphText(int index){Element p=paragraphs.get(index);StringBuilder b=new StringBuilder();NodeList ts=p.getElementsByTagNameNS(W,"t");for(int i=0;i<ts.getLength();i++)b.append(ts.item(i).getTextContent());return b.toString();}
  public void replaceParagraphText(int index,String text){Element p=paragraphs.get(index);NodeList runs=p.getElementsByTagNameNS(W,"r");Element keeper=null;for(int i=0;i<runs.getLength();i++){Element r=(Element)runs.item(i);if(isDescendantOf(r,p)){NodeList ts=r.getElementsByTagNameNS(W,"t");if(ts.getLength()>0){keeper=r;break;}}}if(keeper==null){keeper=document.createElementNS(W,"w:r");p.appendChild(keeper);}NodeList allT=p.getElementsByTagNameNS(W,"t");for(int i=allT.getLength()-1;i>=0;i--){Node n=allT.item(i);if(isDescendantOf(n,p))n.getParentNode().removeChild(n);}Element t=document.createElementNS(W,"w:t");String v=text==null?"":text;if(v.startsWith(" ")||v.endsWith(" "))t.setAttributeNS("http://www.w3.org/XML/1998/namespace","xml:space","preserve");t.setTextContent(v);keeper.appendChild(t);}
  public byte[] serialize()throws Exception{pkg.entries.put("word/document.xml",XmlUtil.bytes(document));return pkg.write();}
  private static boolean isDescendantOf(Node n,Node ancestor){for(Node p=n;p!=null;p=p.getParentNode())if(p==ancestor)return true;return false;}
}
