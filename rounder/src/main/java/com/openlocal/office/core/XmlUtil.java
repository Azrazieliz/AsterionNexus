package com.openlocal.office.core;

import java.io.*;
import java.nio.charset.StandardCharsets;
import javax.xml.parsers.*;
import javax.xml.transform.*;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.w3c.dom.*;
import org.xml.sax.InputSource;

final class XmlUtil {
  private XmlUtil() {}
  static final int MAX_XML_BYTES=32*1024*1024;

  static Document parse(byte[] bytes) throws Exception {
    if(bytes==null||bytes.length==0||bytes.length>MAX_XML_BYTES)
        throw new IOException("XML part exceeds safe extent");
    java.nio.charset.Charset charset=StandardCharsets.UTF_8;
    if(bytes.length>=2){
        int x=bytes[0]&255,y=bytes[1]&255;
        if(x==255&&y==254||x==254&&y==255)charset=StandardCharsets.UTF_16;
        else if(x==0&&y==60)charset=StandardCharsets.UTF_16BE;
        else if(x==60&&y==0)charset=StandardCharsets.UTF_16LE;
    }
    String text=charset.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        .decode(java.nio.ByteBuffer.wrap(bytes)).toString();
    if(text.startsWith("\uFEFF"))text=text.substring(1);
    // Fail closed even on Android implementations lacking Xerces-only flags.
    if(text.indexOf('\0')>=0||text.contains("<!DOCTYPE")||text.contains("<!ENTITY"))
        throw new IOException("External or internal XML entity declarations prohibited");
    DocumentBuilderFactory f=DocumentBuilderFactory.newInstance();
    f.setNamespaceAware(true);f.setValidating(false);f.setExpandEntityReferences(false);
    // Android exposes both XInclude methods even on factories that do
    // not implement the extension. Their defined default is off. Never
    // continue with an implementation reporting includes are enabled.
    try{f.setXIncludeAware(false);}catch(UnsupportedOperationException unsupported){}
    try{
        if(f.isXIncludeAware())throw new IOException("Office includes are not permitted");
    }catch(UnsupportedOperationException unsupported){}
    if(!f.isNamespaceAware()||f.isValidating()||f.isExpandEntityReferences())
        throw new IOException("Required Office parser settings unavailable");
    try{f.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);}catch(Exception ignored){}
    try{f.setFeature("http://xml.org/sax/features/external-general-entities",false);}catch(Exception ignored){}
    try{f.setFeature("http://xml.org/sax/features/external-parameter-entities",false);}catch(Exception ignored){}
    // Android's XMLConstants lacks these Java SE fields; the property URIs
    // retain the same restrictions on parsers that support the attributes.
    try{f.setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD","");}catch(Exception ignored){}
    try{f.setAttribute("http://javax.xml.XMLConstants/property/accessExternalSchema","");}catch(Exception ignored){}
    DocumentBuilder builder=f.newDocumentBuilder();
    if(builder.isValidating()||!builder.isNamespaceAware())throw new IOException("Invalid Office XML parser");
    builder.setEntityResolver((publicId,systemId)->{throw new org.xml.sax.SAXException("External XML entities prohibited");});
    return builder.parse(new InputSource(new StringReader(text)));
  }

  static byte[] bytes(Document doc) throws Exception {
    TransformerFactory tf = TransformerFactory.newInstance();
    try { tf.setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", ""); } catch (Exception ignored) {}
    try { tf.setAttribute("http://javax.xml.XMLConstants/property/accessExternalStylesheet", ""); } catch (Exception ignored) {}
    Transformer t = tf.newTransformer();
    t.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
    t.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "no");
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    t.transform(new DOMSource(doc), new StreamResult(out));
    return out.toByteArray();
  }

  static Element firstChild(Element parent, String local) {
    for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
      if (n instanceof Element && local.equals(n.getLocalName())) return (Element)n;
    }
    return null;
  }

  static String text(Element parent, String local) {
    Element e = firstChild(parent, local); return e == null ? null : e.getTextContent();
  }

  static void removeChildrenByLocal(Element parent, String local) {
    for (Node n = parent.getFirstChild(); n != null;) {
      Node next = n.getNextSibling();
      if (n instanceof Element && local.equals(n.getLocalName())) parent.removeChild(n);
      n = next;
    }
  }
}
