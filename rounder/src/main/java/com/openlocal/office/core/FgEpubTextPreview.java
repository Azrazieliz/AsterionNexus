package com.openlocal.office.core;

import android.graphics.Bitmap;
import android.util.Xml;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import org.xmlpull.v1.XmlPullParser;

/** A text-only EPUB's real first eligible spine text. Render a bounded
 * native reading-text page; verify the entire selected XHTML member and
 * never turn a TOC label, failed image, script or a fabricated cover into
 * completed preview pixels. No full book or chapter string is retained. */
final class FgEpubTextPreview {
    private static final Set<String> BLOCK=Set.of("address","article","aside","blockquote","br","caption","dd","div","dl","dt","figcaption","figure",
        "footer","h1","h2","h3","h4","h5","h6","header","hr","li","main","nav","ol","p","pre","section","table","tbody","td","tfoot","th","thead","tr","ul");
    private static final Set<String> EXCLUDED=Set.of("script","style","iframe","frame","frameset","object","embed","base","template","noscript");
    private FgEpubTextPreview(){}
    private static final class Page{
        final StringBuilder body=new StringBuilder();boolean space=false,line=false,full=false;
        void separator(boolean paragraph){if(body.length()>0){if(paragraph)line=true;else space=true;}}
        void append(String text)throws IOException{
            if(text==null)throw new IOException("Unresolved EPUB text entity");
            for(int at=0;at<text.length();){
                if((at&4095)==0)EpubMetadataLease.active();
                int cp=text.codePointAt(at);at+=Character.charCount(cp);
                if(cp==0||cp==0xfffd||cp>=0xd800&&cp<=0xdfff)throw new IOException("Invalid EPUB source text");
                if(full||body.length()>=FgTextPagePreview.PAGE_CHARS){full=true;continue;}
                if(Character.isWhitespace(cp)||Character.isSpaceChar(cp)){separator(false);continue;}
                int required=Character.charCount(cp)+(body.length()>0&&(line||space)?1:0);
                if(body.length()+required>FgTextPagePreview.PAGE_CHARS){full=true;continue;}
                if(body.length()>0&&(line||space))body.append(line?'\n':' ');
                line=false;space=false;body.appendCodePoint(cp);
            }
        }
    }
    private static boolean hidden(XmlPullParser p){
        if(p.getAttributeValue(null,"hidden")!=null||"true".equalsIgnoreCase(p.getAttributeValue(null,"aria-hidden")))return true;
        String style=p.getAttributeValue(null,"style");
        if(style==null)return false;
        for(String rule:style.toLowerCase(Locale.ROOT).split(";")){
            int colon=rule.indexOf(':');if(colon<=0)continue;
            String key=rule.substring(0,colon).trim(),value=rule.substring(colon+1).trim();
            if(key.equals("display")&&value.startsWith("none")||key.equals("visibility")&&value.startsWith("hidden"))return true;
        }
        return false;
    }
    private static String text(InputStream source)throws Exception{
        XmlPullParser p=Xml.newPullParser();
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true);
        p.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false);
        p.setInput(source,null);
        int bodyDepth=-1,skipDepth=-1;boolean sawBody=false,closedBody=false;Page page=new Page();
        while(true){
            EpubMetadataLease.active();
            int event=p.nextToken();
            if(event==XmlPullParser.END_DOCUMENT)break;
            if(event==XmlPullParser.DOCDECL){
                String value=p.getText();if(value!=null&&(value.contains("[")||value.toUpperCase(Locale.ROOT).contains("ENTITY")))
                    throw new IOException("Unsupported EPUB entity declarations");
            }else if(event==XmlPullParser.START_TAG){
                String name=p.getName().toLowerCase(Locale.ROOT);int depth=p.getDepth();
                if(skipDepth>=0)continue;
                if(name.equals("body")){
                    if(sawBody)throw new IOException("Ambiguous EPUB reading body");
                    sawBody=true;bodyDepth=depth;
                    if(hidden(p))skipDepth=depth;
                    continue;
                }
                if(bodyDepth<0)continue;
                if(EXCLUDED.contains(name)||hidden(p)){skipDepth=depth;continue;}
                if(BLOCK.contains(name))page.separator(true);
            }else if(event==XmlPullParser.END_TAG){
                String name=p.getName().toLowerCase(Locale.ROOT);int depth=p.getDepth();
                if(skipDepth>=0){
                    if(depth==skipDepth){skipDepth=-1;if(depth==bodyDepth){bodyDepth=-1;closedBody=true;}}
                    continue;
                }
                if(bodyDepth<0)continue;
                if(BLOCK.contains(name))page.separator(true);
                if(depth==bodyDepth&&name.equals("body")){bodyDepth=-1;closedBody=true;}
            }else if(bodyDepth>=0&&skipDepth<0&&(event==XmlPullParser.TEXT||event==XmlPullParser.CDSECT||
                event==XmlPullParser.ENTITY_REF||event==XmlPullParser.IGNORABLE_WHITESPACE))page.append(p.getText());
        }
        if(!sawBody||!closedBody||bodyDepth!=-1||skipDepth!=-1)throw new IOException("Incomplete EPUB text body");
        // verifiedMember performs exact expanded extent + CRC at EOF.
        byte[] tail=new byte[65536];while(source.read(tail)!=-1)EpubMetadataLease.active();
        return page.body.toString();
    }
    static Bitmap first(SeekableZip zip,EpubPackageIndex epub)throws IOException{
        try{
            epub.previewSpine();
            for(int i=0;i<epub.count();i++){
                EpubMetadataLease.active();String chapter=epub.chapterPath(i);
                if(chapter==null)throw new IOException("Missing EPUB spine member");
                ZipEntry entry=zip.getEntry(chapter);
                if(entry==null||entry.isDirectory())throw new IOException("Missing EPUB reading member");
                try(InputStream source=zip.verifiedMember(entry)){
                    String page=text(source);
                    if(page.isBlank())continue;
                    return FgTextPagePreview.render(page);
                }
            }
            return null;
        }catch(IOException unavailable){throw unavailable;}
        catch(Exception unavailable){throw new IOException("Exact EPUB first-page source unavailable",unavailable);}
    }
}
