package com.openlocal.office.core;

import org.junit.Test;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;

public final class XmlUtilTest {
    @Test public void validNamespacedPartRoundTrips() throws Exception {
        byte[] source="<a:part xmlns:a=\"urn:nexus:fixture\"><a:text>Translation &amp; source</a:text></a:part>"
            .getBytes(StandardCharsets.UTF_8);
        org.w3c.dom.Document document=XmlUtil.parse(source);
        assertEquals("urn:nexus:fixture",document.getDocumentElement().getNamespaceURI());
        assertEquals("Translation & source",XmlUtil.text(document.getDocumentElement(),"text"));
        assertEquals("Translation & source",XmlUtil.text(
            XmlUtil.parse(XmlUtil.bytes(document)).getDocumentElement(),"text"));
    }

    @Test public void includeMarkupRemainsInert() throws Exception {
        String xml="<part xmlns:xi='http://www.w3.org/2001/XInclude'>"+
            "<xi:include href='urn:fixture:never-resolve'><xi:fallback>not admitted</xi:fallback></xi:include></part>";
        var document=XmlUtil.parse(xml.getBytes(StandardCharsets.UTF_8));
        assertEquals(1,document.getElementsByTagNameNS("http://www.w3.org/2001/XInclude","include").getLength());
    }

    @Test public void externalAndInternalDeclarationsAreRejectedBeforeParsing() {
        for(String xml:new String[]{
            "<!DOCTYPE part SYSTEM \"urn:fixture:never-resolve\"><part/>",
            "<!DOCTYPE part [<!ENTITY fixture \"not admitted\">]><part>&fixture;</part>"}) {
            for(java.nio.charset.Charset charset:new java.nio.charset.Charset[]{
                StandardCharsets.UTF_8,StandardCharsets.UTF_16,StandardCharsets.UTF_16LE,StandardCharsets.UTF_16BE}) {
                assertThrows(IOException.class,()->XmlUtil.parse(xml.getBytes(charset)));
            }
        }
    }

    @Test public void malformedAndEmptyPartsAreRejected() {
        assertThrows(IOException.class,()->XmlUtil.parse(new byte[0]));
        assertThrows(java.nio.charset.CharacterCodingException.class,
            ()->XmlUtil.parse(new byte[]{(byte)0xc3,0x28}));
    }
}
