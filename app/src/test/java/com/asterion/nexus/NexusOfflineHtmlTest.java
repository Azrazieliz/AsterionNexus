package com.asterion.nexus;

import org.junit.Test;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import static org.junit.Assert.*;

public class NexusOfflineHtmlTest {
    private static final String HOST="project.invalid";
    @Test public void actualMimeAndGenericInferenceOnly(){
        assertTrue(NexusOfflineHtmlPolicy.supports("text/html; charset=UTF-8","report"));
        assertTrue(NexusOfflineHtmlPolicy.supports("application/xhtml+xml","report"));
        assertTrue(NexusOfflineHtmlPolicy.supports("application/octet-stream","report.mhtml"));
        assertTrue(NexusOfflineHtmlPolicy.supports("message/rfc822","report.mht"));
        assertFalse(NexusOfflineHtmlPolicy.supports("video/mp4","report.html"));
        assertFalse(NexusOfflineHtmlPolicy.supports("message/rfc822","letter.eml"));
    }
    @Test public void virtualPathNeverCrossesTheMount()throws Exception{
        String expected="reports/表 A+ B%20.html";
        assertEquals(expected,NexusOfflineHtmlPolicy.relative(URI.create(NexusOfflineHtmlPolicy.localUrl(HOST,expected)),HOST));
        for(String url:List.of("https://other.invalid/reports/a.html","file:///data/data/secret","content://a/private",
                "https://project.invalid:443/report.html","https://user@project.invalid/report.html",
                "https://project.invalid/%2e%2e/token.json","https://project.invalid/a/%2e/b",
                "https://project.invalid/a%2fb","https://project.invalid/a%5cb",
                "https://project.invalid/.secret","https://project.invalid/a//b",
                "https://project.invalid/a%00.html","https://project.invalid/%ff.html")){
            try{NexusOfflineHtmlPolicy.relative(URI.create(url),HOST);fail("Admitted "+url);}catch(IOException expectedFailure){}
        }
        // Percent escapes are decoded exactly once, never reinterpreted
        // as a filesystem traversal through a second decode.
        assertEquals("a/%2e%2e/b",NexusOfflineHtmlPolicy.relative(URI.create("https://project.invalid/a/%252e%252e/b"),HOST));
        assertNull(NexusOfflineHtmlPolicy.mime("private.asterion"));
        assertNull(NexusOfflineHtmlPolicy.mime("private.db"));
        assertEquals("font/woff2",NexusOfflineHtmlPolicy.mime("fonts/text.woff2"));
        assertEquals("video/mp4",NexusOfflineHtmlPolicy.mime("clip.mp4"));
    }
    @Test public void accurateByteRangesAndUntrustedRangeRejection()throws Exception{
        assertNull(NexusOfflineHtmlPolicy.range(null,100));
        assertEquals(new NexusOfflineHtmlPolicy.Range(10,19),NexusOfflineHtmlPolicy.range("bytes=10-19",100));
        assertEquals(new NexusOfflineHtmlPolicy.Range(95,99),NexusOfflineHtmlPolicy.range("bytes=95-120",100));
        assertEquals(new NexusOfflineHtmlPolicy.Range(75,99),NexusOfflineHtmlPolicy.range("bytes=-25",100));
        assertEquals(new NexusOfflineHtmlPolicy.Range(0,99),NexusOfflineHtmlPolicy.range("bytes=-1000",100));
        assertEquals(85,NexusOfflineHtmlPolicy.range("bytes=15-",100).length());
        for(String bad:List.of("bytes=100-","bytes=4-2","bytes=-0","bytes=0-5,10-20","bytes=9223372036854775808-","foo")){
            try{NexusOfflineHtmlPolicy.range(bad,100);fail(bad);}catch(IOException expected){}
        }
    }
    @Test public void resumedMediaSeeksFetchOnlyMissingIntervals()throws Exception{
        List<NexusOfflineHtmlPolicy.Range> segments=List.of(new NexusOfflineHtmlPolicy.Range(0,249),
            new NexusOfflineHtmlPolicy.Range(100,300),new NexusOfflineHtmlPolicy.Range(500,700),
            new NexusOfflineHtmlPolicy.Range(650,799));
        assertEquals(new NexusOfflineHtmlPolicy.Slice(200,300,1),NexusOfflineHtmlPolicy.nextSlice(200,850,segments));
        assertEquals(new NexusOfflineHtmlPolicy.Slice(301,499,-1),NexusOfflineHtmlPolicy.nextSlice(301,850,segments));
        assertEquals(new NexusOfflineHtmlPolicy.Slice(500,700,2),NexusOfflineHtmlPolicy.nextSlice(500,850,segments));
        assertEquals(new NexusOfflineHtmlPolicy.Slice(701,799,3),NexusOfflineHtmlPolicy.nextSlice(701,850,segments));
        assertEquals(new NexusOfflineHtmlPolicy.Slice(800,850,-1),NexusOfflineHtmlPolicy.nextSlice(800,850,segments));
        assertEquals(new NexusOfflineHtmlPolicy.Slice(40,70,0),NexusOfflineHtmlPolicy.nextSlice(40,70,segments));
    }
    private static void write(ByteArrayOutputStream out,String text)throws IOException{out.write(text.getBytes(StandardCharsets.UTF_8));}
    private static byte[] savedReport(boolean corrupt,boolean duplicate)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();String b="----SavedBoundaryEW";
        write(out,"MIME-Version: 1.0\r\nContent-Type: multipart/related;\r\n boundary=\""+b+"\"; start=\"<main@report>\"\r\n\r\nSaved report\r\n");
        write(out,"--"+b+"\r\nContent-Type: text/html; charset=UTF-8\r\nContent-ID: <main@report>\r\nContent-Location: https://reports.example/facts/index.html\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\n");
        write(out,"<!doctype html><link rel=3Dstylesheet href=3D'../css/style.css'><main><h1>Quarter =\r\nReport</h1><svg><rect width=3D'16'/></svg><script src=3D'script.js'></script><img src=3D'cid:chart@report'><a href=3D'extra.html#data'>Data</a></main>");
        write(out,"\r\n--"+b+"\r\nContent-Type: text/css\r\nContent-Location: https://reports.example/css/style.css\r\nContent-Transfer-Encoding: 8bit\r\n\r\nmain{display:grid;color:#123456}\n/* \n--"+b+"suffix\n */");
        write(out,"\r\n--"+b+"\r\nContent-Type: text/javascript\r\nContent-Location: script.js\r\n\r\ndocument.querySelector('h1').dataset.ready='yes';");
        write(out,"\r\n--"+b+"\r\nContent-Type: image/png\r\nContent-ID: <chart@report>\r\nContent-Location: https://assets.example/chart.png?v=2\r\nContent-Transfer-Encoding: base64\r\n\r\nAAECA/7/");
        write(out,"\r\n--"+b+"\r\nContent-Type: text/html\r\nContent-Location: extra.html\r\n\r\n<p id=data>48.5 t</p>");
        if(duplicate)write(out,"\r\n--"+b+"\r\nContent-Type: text/plain\r\nContent-Location: extra.html\r\n\r\nconflicting resource");
        if(!corrupt)write(out,"\r\n--"+b+"--\r\n");
        return out.toByteArray();
    }
    private static final class Scratch implements AutoCloseable{
        final Path folder=Files.createTempDirectory("offline-html-fixture");
        Scratch()throws IOException{}
        File store(InputStream in)throws IOException{
            Path output=Files.createTempFile(folder,"part-",".bin");
            try(OutputStream out=Files.newOutputStream(output)){in.transferTo(out);}return output.toFile();
        }
        public void close()throws IOException{
            try(var names=Files.list(folder)){for(Path p:names.toList())Files.deleteIfExists(p);}Files.delete(folder);
        }
    }
    @Test public void streamMimeArchiveWithRealStyledReportAndRelativeDependencies()throws Exception{
        try(Scratch scratch=new Scratch()){
            var archive=NexusOfflineHtmlMimeArchive.parse(new ByteArrayInputStream(savedReport(false,false)),scratch::store);
            assertEquals("https://project.invalid/facts/index.html",archive.entryUrl(HOST));
            String html=new String(Files.readAllBytes(archive.entry().file().toPath()),StandardCharsets.UTF_8);assertTrue(html.contains("Quarter Report"));
            assertTrue(html.contains("href='../css/style.css'"));
            var css=archive.resolve(URI.create("https://project.invalid/css/style.css"),HOST);
            assertTrue(new String(Files.readAllBytes(css.file().toPath()),StandardCharsets.UTF_8).contains("----SavedBoundaryEWsuffix"));
            var js=archive.resolve(URI.create("https://project.invalid/facts/script.js"),HOST);
            assertTrue(new String(Files.readAllBytes(js.file().toPath()),StandardCharsets.UTF_8).contains("dataset.ready"));
            var cid=archive.resolve(URI.create("cid:chart@report"),HOST);
            assertArrayEquals(new byte[]{0,1,2,3,(byte)254,(byte)255},Files.readAllBytes(cid.file().toPath()));
            assertSame(cid,archive.resolve(URI.create("https://assets.example/chart.png?v=2"),HOST));
            assertNull(archive.resolve(URI.create("https://assets.example/chart.png?v=3"),HOST));
            assertNull(archive.resolve(URI.create("https://example.net/not-saved.png"),HOST));
            assertEquals("https://project.invalid/facts/extra.html#data",
                archive.localNavigation(URI.create("https://reports.example/facts/extra.html#data"),HOST));
            assertNull(archive.localNavigation(URI.create("https://example.net/not-saved.html"),HOST));
            assertTrue(archive.origins().contains("https://assets.example"));
            String csp=NexusOfflineHtmlPolicy.csp(archive.origins());
            assertTrue(csp.contains("frame-src 'none'"));assertTrue(csp.contains("worker-src 'none'"));
            assertTrue(csp.contains("https://assets.example"));assertFalse(csp.contains("https://example.net"));
        }
    }
    @Test public void nestedRelatedAndAlternativeSelectOnlyActualHtmlResources()throws Exception{
        String saved="MIME-Version: 1.0\r\nContent-Type: multipart/related; boundary=outer; start=\"<root@report>\"\r\n\r\n"
            +"--outer\r\nContent-Type: multipart/alternative; boundary=variant\r\nContent-ID: <root@report>\r\n\r\n"
            +"--variant\r\nContent-Type: text/plain\r\nContent-Location: https://reports.example/facts/index.html\r\n\r\nPlain alternative\r\n"
            +"--variant\r\nContent-Type: multipart/related; boundary=resources; start=\"<page@report>\"\r\n\r\n"
            +"--resources\r\nContent-Type: text/html; charset=UTF-8\r\nContent-ID: <page@report>\r\nContent-Location: https://reports.example/facts/index.html\r\n\r\n<h1>Nested report</h1><link rel=stylesheet href=style.css>\r\n"
            +"--resources\r\nContent-Type: text/css\r\nContent-Location: style.css\r\n\r\nh1{color:navy}\r\n--resources--\r\nNested epilogue\r\n--variant--\r\n"
            +"--outer\r\nContent-Type: image/png\r\nContent-Location: chart.png\r\nContent-Transfer-Encoding: base64\r\n\r\nAAECA/7/\r\n--outer--\r\n";
        try(Scratch s=new Scratch()){
            var a=NexusOfflineHtmlMimeArchive.parse(new ByteArrayInputStream(saved.getBytes(StandardCharsets.UTF_8)),s::store);
            assertEquals("https://project.invalid/facts/index.html",a.entryUrl(HOST));
            String result=new String(Files.readAllBytes(a.entry().file().toPath()),StandardCharsets.UTF_8);
            assertTrue(result.contains("Nested report"));assertFalse(result.contains("Plain alternative"));
            var style=a.resolve(URI.create("https://project.invalid/facts/style.css"),HOST);
            assertEquals("h1{color:navy}",new String(Files.readAllBytes(style.file().toPath()),StandardCharsets.UTF_8));
            assertArrayEquals(new byte[]{0,1,2,3,(byte)254,(byte)255},Files.readAllBytes(a.resolve(URI.create("https://project.invalid/facts/chart.png"),HOST).file().toPath()));
            assertEquals(a.entry().file(),a.resolve(URI.create("cid:root@report"),HOST).file());
            assertEquals(a.entry().file(),a.resolve(URI.create("cid:page@report"),HOST).file());
        }
        // A missing inner boundary must not be rescued by the outer boundary.
        try(Scratch s=new Scratch()){
            try{NexusOfflineHtmlMimeArchive.parse(new ByteArrayInputStream(saved.replace("--resources--\r\n","").getBytes(StandardCharsets.UTF_8)),s::store);fail("Accepted unclosed nested group");}
            catch(IOException expected){}
        }
    }
    @Test public void nestedRelativeResourcesUseTheirOwnExactRootWithoutDuplicatePrefixes()throws Exception{
        String m="MIME-Version: 1.0\r\nContent-Type: multipart/related; boundary=outer\r\n"
            +"Content-Location: https://reports.example/saved/report.html\r\n\r\n"
            +"--outer\r\nContent-Type: text/html\r\nContent-Location: report.html\r\n\r\n<a href='details/charts/index.html'>Table</a>\r\n"
            +"--outer\r\nContent-Type: multipart/related; boundary=child\r\nContent-Location: details/\r\nContent-ID: <child@report>\r\n\r\n"
            +"--child\r\nContent-Type: text/html\r\nContent-Location: charts/index.html\r\n\r\n<link rel=stylesheet href=style.css><p>Table</p>\r\n"
            +"--child\r\nContent-Type: text/css\r\nContent-Location: style.css\r\n\r\np{color:navy}\r\n--child--\r\n"
            +"--outer\r\nContent-Type: text/css\r\nContent-Location: style.css\r\n\r\np{color:green}\r\n--outer--\r\n";
        try(Scratch s=new Scratch()){
            var a=NexusOfflineHtmlMimeArchive.parse(new ByteArrayInputStream(m.getBytes(StandardCharsets.UTF_8)),s::store);
            URI primary=URI.create(a.entryUrl(HOST)),child=primary.resolve("details/charts/index.html");
            assertEquals("https://project.invalid/saved/report.html",primary.toString());
            assertEquals(a.resolve(child,HOST).file(),a.resolve(URI.create("cid:child@report"),HOST).file());
            assertEquals("p{color:navy}",new String(Files.readAllBytes(a.resolve(child.resolve("style.css"),HOST).file().toPath()),StandardCharsets.UTF_8));
            assertEquals("p{color:green}",new String(Files.readAllBytes(a.resolve(primary.resolve("style.css"),HOST).file().toPath()),StandardCharsets.UTF_8));
            assertNull(a.resolve(primary.resolve("details/style.css"),HOST));
            assertNull(a.resolve(primary.resolve("details/charts/charts/style.css"),HOST));
        }
        // If the nested group is itself the selected outer root, retain its
        // directory once, including resources belonging to its parent group.
        String selected=m.replace("boundary=outer\r\n","boundary=outer; start=\"<child@report>\"\r\n");
        try(Scratch s=new Scratch()){
            // Parent resource must not collide with the selected nested
            // resource: use an explicit independent parent address.
            selected=selected.replace("Content-Location: report.html","Content-Location: https://reports.example/saved/report.html")
                .replace("Content-Location: style.css\r\n\r\np{color:green}","Content-Location: https://reports.example/saved/style.css\r\n\r\np{color:green}");
            var a=NexusOfflineHtmlMimeArchive.parse(new ByteArrayInputStream(selected.getBytes(StandardCharsets.UTF_8)),s::store);
            URI primary=URI.create(a.entryUrl(HOST));
            assertEquals("https://project.invalid/saved/details/charts/index.html",primary.toString());
            assertEquals("p{color:navy}",new String(Files.readAllBytes(a.resolve(primary.resolve("style.css"),HOST).file().toPath()),StandardCharsets.UTF_8));
            assertNull(a.resolve(primary.resolve("charts/style.css"),HOST));
        }
    }

    @Test public void refusesIncompleteAndDuplicateMhtmlMembersRatherThanInventingBytes()throws Exception{
        for(byte[] input:new byte[][]{savedReport(true,false),savedReport(false,true)}){
            try(Scratch scratch=new Scratch()){
                try{NexusOfflineHtmlMimeArchive.parse(new ByteArrayInputStream(input),scratch::store);fail("Accepted ambiguous or incomplete MHTML");}
                catch(IOException expected){}
            }
        }
    }
    @Test public void passiveProjectionKeepsAuthoredTextWithoutScriptsOrCss()throws Exception{
        String source="<html><head><style>.x{color:red}</style></head><body><h1>Report</h1><svg><text>Diagram internals</text></svg><p>Total 48.5 t</p><script>window.fake='malicious'</script></body></html>";
        StringBuilder text=new StringBuilder();NexusHtmlTextStream.project(new StringReader(source),text::append);
        assertTrue(text.toString().contains("Total 48.5 t"));assertFalse(text.toString().contains("window.fake"));
        assertFalse(text.toString().contains("color:red"));assertTrue(text.toString().contains("Diagram internals"));
    }

    @Test public void svgzDerivativeDecodesAndRejectsDamagedTrailer()throws Exception{
        byte[] svg="<svg xmlns='http://www.w3.org/2000/svg'><path d='M0 0 L40 40'/></svg>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        ByteArrayOutputStream encoded=new ByteArrayOutputStream();try(var gzip=new java.util.zip.GZIPOutputStream(encoded)){gzip.write(svg);}
        byte[] bytes=encoded.toByteArray();try(var in=NexusOfflineHtmlPolicy.svgz(new ByteArrayInputStream(bytes))){assertArrayEquals(svg,in.readAllBytes());}
        byte[] broken=bytes.clone();broken[broken.length-8]^=1;
        try(var in=NexusOfflineHtmlPolicy.svgz(new ByteArrayInputStream(broken))){in.readAllBytes();fail("Accepted changed compressed SVG checksum");}
        catch(IOException expected){}
    }

    @Test public void authorizedProjectBinaryDataIsOpaqueNotNavigableOrScriptMime()throws Exception{
        for(String path:List.of("kinetic/Aperture.asterion","kinetic/Mechanism.astk","kinetic/Palette.asta","geometry/model.glb","data/payload.bin")){
            assertNull(NexusOfflineHtmlPolicy.projectMime(path,false));
            String mime=NexusOfflineHtmlPolicy.projectMime(path,true);
            assertEquals("application/octet-stream",mime);assertTrue(NexusOfflineHtmlPolicy.safeMime(mime));assertFalse(NexusOfflineHtmlPolicy.html(mime));
            assertEquals(path,NexusOfflineHtmlPolicy.relative(java.net.URI.create(NexusOfflineHtmlPolicy.localUrl(HOST,path)),HOST));
        }
        assertNull(NexusOfflineHtmlPolicy.projectMime("private/signing.pem",true));assertNull(NexusOfflineHtmlPolicy.projectMime("config/session.cookies",true));
    }

    @Test public void passiveAnalysisUsesAuthoredAlternativesButNotUrlsOrScripts()throws Exception{
        String source="<p>Measured river flow</p><figure><img src='private/report.png' ALT='Section A &amp; B: 14.2 m³/s' alt='false duplicate' /><figcaption>Observed after rain.</figcaption></figure>"
            +"<template><img alt='inactive hidden'></template><script>window.fake='<img alt=notEvidence>';</script><img alt=diagram><img src='secret.png'><svg aria-label='Tidal sectors'></svg><canvas ARIA-LABEL='Measured flow chart'></canvas>";
        StringBuilder text=new StringBuilder();NexusHtmlTextStream.projectEvidence(new StringReader(source),text::append);
        assertTrue(text.toString().contains("[Authored image alternative: Section A & B: 14.2 m³/s]"));
        assertTrue(text.toString().contains("Observed after rain."));assertTrue(text.toString().contains("[Authored image alternative: diagram]"));
        assertTrue(text.toString().contains("[Authored graphic label: Tidal sectors]"));assertTrue(text.toString().contains("[Authored graphic label: Measured flow chart]"));
        for(String absent:new String[]{"private/report.png","false duplicate","inactive hidden","notEvidence","secret.png"})assertFalse(text.toString().contains(absent));
        StringBuilder ordinary=new StringBuilder();NexusHtmlTextStream.project(new StringReader(source),ordinary::append);
        assertFalse(ordinary.toString().contains("Authored image alternative"));
    }

    @Test public void exactFileAliasesProjectOnlyArchivedResourcesAndRetainOriginal()throws Exception{
        String html="<base href='file:///C:/saved/pages/'><link rel=stylesheet href='file:///C:/saved/css/site.css'>"
            +"<img src='file:///C:/saved/media/diagram.svg?rev=1'><img src='file:///private/missing.png'>"
            +"<a href='file://archive-server/share/report.html#section'>Saved page</a>"
            +"<img src='cid:anonymous@report'><script>window.x='file:///C:/saved/css/site.css'</script>"
            +"<p>file:///C:/saved/css/site.css</p><style>body{background:url(file:///C:/saved/media/diagram.svg?rev=1)}</style>"
            +"<div style='background:url(&quot;file:///C:/saved/media/diagram.svg?rev=1&quot;)'></div>";
        String css="@import \"file:///C:/saved/css/fonts.css\"; a{background:url('file:///C:/saved/media/diagram.svg?rev=1');"
            +"content:\"file:///C:/saved/css/site.css\";mask:url(../media/diagram.svg?rev=1)}"
            +"/* file:///C:/saved/css/site.css */";
        String m="MIME-Version: 1.0\r\nContent-Type: multipart/related; boundary=example\r\n\r\n"
            +"--example\r\nContent-Type: text/html; charset=UTF-8\r\nContent-Location: file:///C:/saved/pages/report.html\r\n\r\n"+html
            +"\r\n--example\r\nContent-Type: text/css\r\nContent-Location: file:///C:/saved/css/site.css\r\n\r\n"+css
            +"\r\n--example\r\nContent-Type: text/css\r\nContent-Location: file:///C:/saved/css/fonts.css\r\n\r\n@font-face{}"
            +"\r\n--example\r\nContent-Type: image/svg+xml\r\nContent-Location: file:///C:/saved/media/diagram.svg?rev=1\r\n\r\n<svg/>"
            +"\r\n--example\r\nContent-Type: text/html\r\nContent-Location: file://archive-server/share/report.html\r\n\r\n<link href=style.css><p id=section>Data</p>"
            +"\r\n--example\r\nContent-Type: text/css\r\nContent-Location: file://archive-server/share/style.css\r\n\r\np{color:navy}"
            +"\r\n--example\r\nContent-Type: image/png\r\nContent-ID: <anonymous@report>\r\n\r\nbytes"
            +"\r\n--example--\r\n";
        try(Scratch s=new Scratch()){
            var a=NexusOfflineHtmlMimeArchive.parse(new ByteArrayInputStream(m.getBytes(StandardCharsets.UTF_8)),s::store);
            File projected=Files.createTempFile(s.folder,"display-",".html").toFile();
            var outcome=NexusOfflineHtmlArchiveProjection.render(a.entry(),a,HOST,projected,()->{});
            String shown=new String(Files.readAllBytes(projected.toPath()),StandardCharsets.UTF_8);
            assertTrue(outcome.changed());assertTrue(outcome.unresolvedAbsolute());
            assertTrue(shown,shown.contains("https://project.invalid/C:/saved/css/site.css"));
            assertTrue(shown,shown.contains("https://project.invalid/C:/saved/pages/"));
            assertTrue(shown,shown.contains("https://project.invalid/C:/saved/media/diagram.svg?rev=1"));
            assertTrue(shown,shown.contains("file:///private/missing.png"));
            assertTrue(shown,shown.contains("window.x='file:///C:/saved/css/site.css'"));
            assertTrue(shown,shown.contains("<p>file:///C:/saved/css/site.css</p>"));
            assertEquals(html,new String(Files.readAllBytes(a.entry().file().toPath()),StandardCharsets.UTF_8));
            assertNull(a.resolve(URI.create("file:///C:/saved/css/site.css"),HOST));
            assertNull(a.resolve(URI.create("file:///private/missing.png"),HOST));
            assertNull(a.resolve(URI.create("https://project.invalid/C:/saved/media/diagram.svg?rev=99"),HOST));
            var style=a.resolve(URI.create("https://project.invalid/C:/saved/css/site.css"),HOST);
            File cssDisplay=Files.createTempFile(s.folder,"display-",".css").toFile();
            assertTrue(NexusOfflineHtmlArchiveProjection.render(style,a,HOST,cssDisplay,()->{}).changed());
            String cssShown=new String(Files.readAllBytes(cssDisplay.toPath()),StandardCharsets.UTF_8);
            assertTrue(cssShown,cssShown.contains("@import \"https://project.invalid/C:/saved/css/fonts.css\""));
            assertTrue(cssShown,cssShown.contains("url('https://project.invalid/C:/saved/media/diagram.svg?rev=1')"));
            assertTrue(cssShown,cssShown.contains("content:\"file:///C:/saved/css/site.css\""));
            assertTrue(cssShown,cssShown.contains("/* file:///C:/saved/css/site.css */"));
            assertTrue(cssShown,cssShown.contains("url(../media/diagram.svg?rev=1)"));
            assertEquals(css,new String(Files.readAllBytes(style.file().toPath()),StandardCharsets.UTF_8));
            String page=a.rewriteReference(a.entry(),"file://archive-server/share/report.html#section",HOST,false);
            URI uri=URI.create(page);
            assertNotEquals(HOST,uri.getHost());assertTrue(a.owns(uri,HOST));
            assertEquals(page,a.localNavigation(uri,HOST));assertNotNull(a.resolve(uri.resolve("style.css"),HOST));
            URI restored=a.restoredLocation(a.savedLocation(uri,HOST),"another.invalid");
            assertEquals("/share/report.html",restored.getPath());assertEquals("section",restored.getFragment());
            assertTrue(a.owns(restored,"another.invalid"));assertFalse(a.owns(restored,HOST));
            assertNotNull(a.resolve(restored,"another.invalid"));
            assertNotNull(a.resolve(URI.create(a.rewriteReference(a.entry(),"cid:anonymous@report",HOST,false)),HOST));
            var aliases=a.dynamicAliases(HOST);
            assertEquals("https://project.invalid/C:/saved/media/diagram.svg?rev=1",aliases.get("file:///C:/saved/media/diagram.svg?rev=1"));
            assertNotNull(aliases.get("cid:anonymous@report"));assertFalse(aliases.containsKey("file:///private/missing.png"));
            for(String destination:aliases.values()){URI exact=URI.create(destination);assertTrue(a.owns(exact,HOST));assertNotNull(a.resolve(exact,HOST));}
            assertFalse(a.renderingOrigins(HOST).stream().anyMatch(x->x.startsWith("file:")));
        }
    }
    @Test public void oversizedOpaqueAttributeAndCssContentRemainWhole()throws Exception{
        String huge="data:image/png;base64,"+"A".repeat(100_000);
        String html="<img src='"+huge+"'><script>const x='file:///known.png'</script>";
        StringWriter output=new StringWriter();
        NexusOfflineHtmlArchiveProjection.project("text/html",new StringReader(html),output,(url,base)->null,256);
        assertEquals(html,output.toString());
        String css="a{background:url("+huge+");content:'file:///known.png';background-image:image-set(url('file:///known.png') 1x,'file:///known.png' 2x)}";
        output=new StringWriter();
        NexusOfflineHtmlArchiveProjection.project("text/css",new StringReader(css),output,(url,base)->url.equals("file:///known.png")?"https://project.invalid/known.png":null,256);
        assertEquals(css.replace("url('file:///known.png') 1x,'file:///known.png'","url('https://project.invalid/known.png') 1x,'https://project.invalid/known.png'"),output.toString());
    }
}
