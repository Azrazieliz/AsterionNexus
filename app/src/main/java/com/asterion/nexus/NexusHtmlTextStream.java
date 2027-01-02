package com.asterion.nexus;

import java.io.*;
import java.util.*;
import java.nio.charset.*;
import java.util.regex.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;

/** Passive HTML reading projection. This is intentionally a text reader,
 * not a browser or CSS layout engine. No source markup, URLs, scripts, frames,
 * styles, images, forms or other resource requests reach the reader WebView.
 * Ordinary document-order prose and block boundaries stream to bounded pages.
 * HTML's tolerable omitted end tags and entity syntax do not require a DOM. */
final class NexusHtmlTextStream {
    interface TextSink { void write(String text)throws IOException; }
    interface BoundarySink { void checkpoint(State state)throws IOException; }
    /** A safe main-loop boundary, never inside a tag, entity or raw-text
     * token. The offset is a logical decoded UTF-16 position, including
     * pushback corrections. No decoder lookahead or HTML token is lost. */
    static final class State {
        final long position;
        final boolean hasText,space,head;
        final int breaks,pre,templates,svg;
        State(long position,boolean hasText,boolean space,boolean head,int breaks,int pre,int templates,int svg){
            if(position<0||breaks<0||breaks>1||pre<0||templates<0||svg<0)throw new IllegalArgumentException("Invalid passive HTML checkpoint");
            this.position=position;this.hasText=hasText;this.space=space;this.head=head;
            this.breaks=breaks;this.pre=pre;this.templates=templates;this.svg=svg;
        }
    }
    private static final Set<String> BLOCK=Set.of("address","article","aside","blockquote","caption","center","dd","details","dialog",
        "div","dl","dt","fieldset","figcaption","figure","footer","form","h1","h2","h3","h4","h5","h6",
        "header","hgroup","hr","li","main","menu","nav","ol","p","pre","section","summary","table","ul","tr","mbp:pagebreak");
    private static final Set<String> HEAD=Set.of("base","basefont","bgsound","link","meta","title","noscript","noframes","script","style","template");
    private static final Set<String> INACTIVE_RAW=Set.of("script","style","iframe","xmp","noembed","noframes");
    private static final int[] C1={0x20ac,0x81,0x201a,0x192,0x201e,0x2026,0x2020,0x2021,0x2c6,0x2030,
        0x160,0x2039,0x152,0x8d,0x17d,0x8f,0x90,0x2018,0x2019,0x201c,0x201d,0x2022,0x2013,0x2014,
        0x2dc,0x2122,0x161,0x203a,0x153,0x9d,0x17e,0x178};
    private final PushbackReader input;
    private final TextSink output;
    private final boolean proseOnly;
    private final StringBuilder pending=new StringBuilder(8192);
    private boolean hasText,space,head;
    private int breaks,pre,templates,svg;
    private long reads,position,lastBoundary;
    private BoundarySink boundary;
    private boolean selfClosed,evidence,imageDescribed;
    private NexusHtmlTextStream(Reader input,TextSink output,boolean proseOnly){
        this.input=new PushbackReader(new BufferedReader(input,64*1024),4);this.output=output;this.proseOnly=proseOnly;
    }
    static void project(Reader input,TextSink output)throws IOException{new NexusHtmlTextStream(input,output,false).parse();}
    /** Faithful passive analysis projection: authored image alternative text
     * is identified as a description rather than inferred visual evidence.
     * Viewer/prose projections and their retained checkpoint meaning stay unchanged. */
    static void projectEvidence(Reader input,TextSink output)throws IOException{
        NexusHtmlTextStream reader=new NexusHtmlTextStream(input,output,false);reader.evidence=true;reader.parse();
    }
    /** Training prose must not mistake viewer placeholders or text inside
     * a graphic for the author's textual continuation. The ordinary reader
     * keeps its existing image placeholder semantics. */
    static void projectProse(Reader input,TextSink output)throws IOException{new NexusHtmlTextStream(input,output,true).parse();}
    /** Resume after independently re-reading the same source's decoded
     * prefix through its charset decoder. This consumes/checks the original
     * raw bytes again, but does not reparse HTML or rewrite its text prefix.
     * Only safe main-loop states are accepted from the signed host journal. */
    static void projectResumable(Reader input,TextSink output,boolean proseOnly,State state,BoundarySink checkpoint)throws IOException{
        if(state!=null){
            long left=state.position;char[] chars=new char[8192];
            while(left>0){
                NexusSpreadsheetStream.active();
                int n=input.read(chars,0,(int)Math.min(chars.length,left));
                if(n<=0)throw new IOException("HTML source ended before its retained projection boundary");
                left-=n;
            }
        }
        NexusHtmlTextStream parser=new NexusHtmlTextStream(input,output,proseOnly);
        parser.boundary=checkpoint;
        if(state!=null){
            parser.position=parser.lastBoundary=state.position;
            parser.hasText=state.hasText;parser.space=state.space;parser.head=state.head;
            parser.breaks=state.breaks;parser.pre=state.pre;parser.templates=state.templates;parser.svg=state.svg;
        }
        parser.parse();
    }
    /** HTML permits an encoding declaration within its first 1024 bytes.
     * Inspect only that bounded prefix; the remaining source is never parsed
     * into a DOM or replayed through the original stream. BOM takes priority.
     * Undeclared text keeps the established strict UTF-8 reader behaviour. */
    static Reader reader(InputStream original)throws IOException{
        byte[] prefix=new byte[1024];int length=0;
        while(length<prefix.length){
            int n=original.read(prefix,length,prefix.length-length);if(n<0)break;
            if(n==0)throw new IOException("Incomplete HTML input");length+=n;
        }
        Charset charset=StandardCharsets.UTF_8;int skip=0;
        if(length>=3&&(prefix[0]&255)==0xef&&(prefix[1]&255)==0xbb&&(prefix[2]&255)==0xbf)skip=3;
        else if(length>=2&&(prefix[0]&255)==0xff&&(prefix[1]&255)==0xfe){charset=StandardCharsets.UTF_16LE;skip=2;}
        else if(length>=2&&(prefix[0]&255)==0xfe&&(prefix[1]&255)==0xff){charset=StandardCharsets.UTF_16BE;skip=2;}
        else{
            Pattern charsetParameter=Pattern.compile("(?i)(?:^|;)\\s*charset\\s*=\\s*['\"]?([^;\\s'\"]+)");
            String label=null;
            // Jsoup reads only the prefix in memory; no browser, network or
            // linked resources are involved. Comments/raw script text cannot
            // masquerade as meta elements.
            for(Element meta:Jsoup.parse(new String(prefix,0,length,StandardCharsets.ISO_8859_1)).select("meta")){
                if(meta.parents().stream().anyMatch(e->e.normalName().equals("template")))continue;
                if(meta.hasAttr("charset"))label=meta.attr("charset");
                else if(meta.attr("http-equiv").equalsIgnoreCase("content-type")){
                    Matcher match=charsetParameter.matcher(meta.attr("content"));if(match.find())label=match.group(1);
                }
                if(label!=null&&!label.isBlank())break;label=null;
            }
            if(label!=null){
                String encoding=label.trim().toLowerCase(Locale.ROOT);
                // HTML maps these historical labels to Windows-1252, and
                // UTF-16 declarations without a BOM to UTF-8.
                if(Set.of("iso-8859-1","iso_8859-1","latin1","latin-1","us-ascii","ascii","windows-1252").contains(encoding))encoding="windows-1252";
                else if(Set.of("utf-16","utf-16le","utf-16be").contains(encoding))encoding="UTF-8";
                try{charset=Charset.forName(encoding);}
                catch(IllegalArgumentException unavailable){throw new IOException("Unsupported declared HTML encoding "+encoding,unavailable);}
            }
        }
        return new InputStreamReader(new SequenceInputStream(new ByteArrayInputStream(prefix,skip,length-skip),original),
            charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT));
    }
    private int get()throws IOException{
        if((++reads&8191L)==0)NexusSpreadsheetStream.active();
        int c=input.read();if(c!=-1)position=Math.incrementExact(position);return c;
    }
    private void unread(int ch)throws IOException{if(ch!=-1){input.unread(ch);position--;}}
    private void checkpoint()throws IOException{
        if(boundary==null||position-lastBoundary<65536L)return;
        flush();
        boundary.checkpoint(new State(position,hasText,space,head,breaks,pre,templates,svg));
        lastBoundary=position;
    }
    private static boolean alpha(int c){return c>='a'&&c<='z'||c>='A'&&c<='Z';}
    private static boolean digit(int c){return c>='0'&&c<='9';}
    private static char lower(int c){return (char)(c>='A'&&c<='Z'?c+32:c);}
    private static boolean ws(int c){return c==' '||c=='\t'||c=='\r'||c=='\n'||c=='\f';}
    private static boolean delimiter(int c){return c==-1||c=='/'||c=='>'||ws(c);}
    private boolean visible(){return !head&&templates==0&&svg==0;}
    private void flush()throws IOException{if(pending.length()>0){output.write(pending.toString());pending.setLength(0);}}
    private void append(char c)throws IOException{pending.append(c);if(pending.length()>=8192)flush();}
    private void separation(int count){if(visible()&&hasText){breaks=Math.max(breaks,count);space=false;}}
    private void explicitBreak()throws IOException{
        if(!visible())return;
        if(breaks>0){for(int i=0;i<breaks;i++)append('\n');breaks=0;}
        append('\n');space=false;hasText=true;
    }
    private void text(int value,boolean literal)throws IOException{
        if(!visible())return;
        char c=(char)(value==0?0xfffd:value);
        if(!literal&&pre==0&&ws(c)){if(hasText&&breaks==0)space=true;return;}
        if(breaks>0){for(int i=0;i<breaks;i++)append('\n');breaks=0;space=false;}
        else if(space){append(' ');space=false;}
        append(c);hasText=true;
    }
    private void value(String value,boolean literal)throws IOException{for(int i=0;i<value.length();i++)text(value.charAt(i),literal);}
    private String entity()throws IOException{
        int next=get();
        if(next=='#'){
            int prefix=get();boolean hex=prefix=='x'||prefix=='X';int d=hex?get():prefix;
            long code=0;boolean seen=false,overflow=false;int radix=hex?16:10;
            while((hex?(digit(d)||d>='a'&&d<='f'||d>='A'&&d<='F'):digit(d))){
                seen=true;int number=Character.digit(d,radix);
                if(!overflow){code=code*radix+number;if(code>0x10ffffL)overflow=true;}
                d=get();
            }
            if(!seen){unread(d);return hex?"&#"+(char)prefix:"&#";}
            if(d!=';')unread(d);
            int point=(int)code;
            if(overflow||point==0||point>=0xd800&&point<=0xdfff)point=0xfffd;
            else if(point>=0x80&&point<=0x9f)point=C1[point-0x80];
            return new String(Character.toChars(point));
        }
        // A named HTML5 entity has a finite vocabulary. Retain at most a
        // small prefix sufficient for all names; the remaining source is
        // consumed normally, never discarded or capped.
        if(!alpha(next)){unread(next);return "&";}
        StringBuilder candidate=new StringBuilder("&");
        while((alpha(next)||digit(next))&&candidate.length()<64){candidate.append((char)next);next=get();}
        if(next==';')candidate.append(';');else unread(next);
        return Parser.unescapeEntities(candidate.toString(),false);
    }
    private void declaration()throws IOException{
        int a=get(),b=get();
        if(a=='-'&&b=='-'){
            int dashes=0,c,n=0;boolean bang=false;
            while((c=get())!=-1){
                if(c=='>'&&(n==0||n==1&&dashes==1||dashes>=2||bang))return;
                bang=c=='!'&&dashes>=2;dashes=c=='-'?Math.min(2,dashes+1):0;n=Math.min(2,n+1);
            }
            return;
        }
        unread(b);unread(a);declarationEnd();
    }
    private void declarationEnd()throws IOException{
        int quote=0,c;while((c=get())!=-1){
            if(quote!=0){if(c==quote)quote=0;continue;}
            if(c=='"'||c=='\'')quote=c;else if(c=='>')return;
        }
    }
    /** Consume arbitrary attribute lengths without retaining attributes.
     * Quotes delimit only quoted attribute values, not malformed unquoted
     * names/values. Thus a literal apostrophe can't hide the remaining file. */
    private boolean tagEnd()throws IOException{return tagEnd(null);}
    private boolean tagEnd(String descriptionAttribute)throws IOException{
        boolean inspectImage=descriptionAttribute!=null;
        String descriptionLabel="alt".equals(descriptionAttribute)?"[Authored image alternative: ":"[Authored graphic label: ";
        final int BEFORE=0,NAME=1,AFTER_NAME=2,BEFORE_VALUE=3,VALUE=4,QUOTED=5;
        int state=BEFORE,quote=0,c;selfClosed=false;
        boolean slash=false,alt=false,seenAlt=false,describing=false;
        StringBuilder attribute=inspectImage?new StringBuilder(descriptionAttribute.length()+1):null;
        while((c=get())!=-1){
            if(state==QUOTED){
                if(c==quote){if(describing){value("]",false);separation(1);}describing=false;alt=false;state=BEFORE;}
                else if(alt){if(!describing&&!ws(c)){separation(1);value(descriptionLabel,false);describing=true;imageDescribed=true;}
                    if(describing){if(c=='&')value(entity(),false);else text(c,false);}}
                continue;
            }
            if(c=='>'){if(describing){value("]",false);separation(1);}selfClosed=slash;return true;}
            if(!ws(c))slash=c=='/'&&state!=VALUE&&state!=QUOTED&&state!=BEFORE_VALUE;
            if(state==BEFORE){if(!ws(c)&&c!='/'){state=NAME;if(inspectImage){attribute.setLength(0);attribute.append(lower(c));}}}
            else if(state==NAME){
                if(c=='='||ws(c)||c=='/'){
                    alt=inspectImage&&!seenAlt&&attribute.toString().equals(descriptionAttribute);seenAlt|=alt;
                    if(c=='=')state=BEFORE_VALUE;else if(ws(c))state=AFTER_NAME;else {state=BEFORE;alt=false;}
                }else if(inspectImage&&attribute.length()<=descriptionAttribute.length())attribute.append(lower(c));
            }else if(state==AFTER_NAME){
                if(c=='=')state=BEFORE_VALUE;
                else if(!ws(c)&&c!='/'){state=NAME;alt=false;if(inspectImage){attribute.setLength(0);attribute.append(lower(c));}}
                else if(c=='/'){state=BEFORE;alt=false;}
            }else if(state==BEFORE_VALUE){
                if(c=='"'||c=='\''){quote=c;state=QUOTED;}
                else if(!ws(c)){state=VALUE;if(alt){separation(1);value(descriptionLabel,false);describing=true;imageDescribed=true;if(c=='&')value(entity(),false);else text(c,false);}}
            }else if(state==VALUE){
                if(ws(c)){if(describing){value("]",false);separation(1);}state=BEFORE;describing=false;alt=false;}
                else if(alt){if(c=='&')value(entity(),false);else text(c,false);}
            }
        }
        if(describing){value("]",false);separation(1);}
        return false;
    }
    private String tagName(int first)throws IOException{
        StringBuilder name=new StringBuilder(24);int c=first;boolean longName=false;
        while(!delimiter(c)){
            if(name.length()<64)name.append(lower(c));else longName=true;
            c=get();
        }
        unread(c);return longName?"":name.toString();
    }
    /** Consume raw-text or RCDATA elements up to their actual end tag. A
     * script's apparent HTML tags remain inert. Textarea/title character
     * references are decoded only where visible; xmp is literal text. */
    private void raw(String name,boolean show,boolean references)throws IOException{
        int c;
        while((c=get())!=-1){
            if(c=='<'){
                int slash=get();
                if(slash=='/'){
                    StringBuilder match=new StringBuilder("</");boolean exact=true;
                    for(int i=0;i<name.length();i++){
                        int n=get();
                        if(n==-1){exact=false;break;}
                        if(lower(n)!=name.charAt(i)){
                            if(n=='<')unread(n);else match.append((char)n);exact=false;break;
                        }
                        match.append((char)n);
                    }
                    if(exact){int tail=get();if(tail!=-1&&delimiter(tail)){unread(tail);if(tagEnd())return;}else unread(tail);}
                    if(show)value(match.toString(),true);
                }else{if(show)text('<',true);unread(slash);}
            }else if(show){
                if(c=='&'&&references)value(entity(),true);else text(c,true);
            }
        }
    }
    private void tag(boolean end,String name)throws IOException{
        if(name.isEmpty())return;
        if(proseOnly){
            if(name.equals("svg")){if(end){if(svg>0)svg--;}else if(!selfClosed)svg=Math.incrementExact(svg);return;}
            if(svg>0){if(!end&&(INACTIVE_RAW.contains(name)||name.equals("title")||name.equals("textarea")))raw(name,false,false);return;}
        }
        if(end){
            if(name.equals("template")){if(templates>0)templates--;return;}
            if(templates>0)return;
            if(name.equals("head")){head=false;return;}
            if(!visible())return;
            if(name.equals("pre")&&pre>0)pre--;
            if(name.equals("td")||name.equals("th")){if(hasText){append('\t');space=false;}return;}
            if(BLOCK.contains(name))separation(1);
            return;
        }
        if(name.equals("template")){templates=Math.addExact(templates,1);return;}
        if(templates>0){
            if(INACTIVE_RAW.contains(name)||name.equals("title")||name.equals("textarea"))raw(name,false,false);
            return;
        }
        if(name.equals("head")){head=true;return;}
        if(name.equals("body"))head=false;
        if(head&&!HEAD.contains(name)&&!name.equals("html"))head=false; // implicit end of head
        if(INACTIVE_RAW.contains(name)||name.equals("noscript")&&head){
            boolean show=name.equals("xmp")&&visible();
            if(show)separation(1);
            raw(name,show,false);if(show)separation(1);return;
        }
        if(name.equals("title")||name.equals("textarea")){
            boolean show=name.equals("textarea")&&visible();
            if(show)separation(1);raw(name,show,true);if(show)separation(1);return;
        }
        if(name.equals("plaintext")){
            int c;while((c=get())!=-1)if(visible())text(c,true);return;
        }
        if(!visible())return;
        if(name.equals("br")){explicitBreak();return;}
        if(name.equals("img")){if(!proseOnly&&(!evidence||!imageDescribed))text(0xfffc,false);return;} // original reader's passive image placeholder
        if(BLOCK.contains(name))separation(1);
        if(name.equals("pre"))pre=Math.addExact(pre,1);
    }
    private void parse()throws IOException{
        int c;
        while(true){
            checkpoint();
            c=get();if(c==-1)break;
            if(c=='<'){
                int first=get();
                if(first=='!'){declaration();continue;}
                if(first=='?'){declarationEnd();continue;}
                boolean end=first=='/';int start=end?get():first;
                if(alpha(start)){
                    String name=tagName(start);
                    imageDescribed=false;
                    String description=evidence&&!end&&visible()?switch(name){case "img"->"alt";case "svg","canvas"->"aria-label";default->null;}:null;
                    if(tagEnd(description))tag(end,name);
                }else{
                    text('<',false);if(end)text('/',false);unread(start);
                }
            }else if(c=='&'){
                String decoded=entity();
                if(head&&templates==0&&decoded.chars().anyMatch(ch->!ws(ch)))head=false;
                value(decoded,false);
            }else{
                if(head&&templates==0&&!ws(c))head=false;
                text(c,false);
            }
        }
        flush();
    }
}
