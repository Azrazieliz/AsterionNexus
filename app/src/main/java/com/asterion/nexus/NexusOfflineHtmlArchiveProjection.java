package com.asterion.nexus;

import java.io.*;
import java.nio.charset.*;
import java.util.*;
import java.util.regex.*;
import org.jsoup.Jsoup;
import org.jsoup.parser.Parser;

/** Streaming display-only projection of an admitted MIME part. Only
 * actual HTML URL attributes and CSS resource syntax are eligible for
 * exact archive alias substitution. Visible prose, script bodies, CSS
 * comments/content strings, and unmatched resource addresses are copied.
 * The original staged bytes are never changed. */
final class NexusOfflineHtmlArchiveProjection {
    interface Linker { String replace(String url,boolean baseAttribute); }
    private static final Set<String> URL_ATTRIBUTES=Set.of("href","src","poster","background","xlink:href","data","cite","longdesc",
        "action","formaction","profile","manifest","xml:base","usemap","codebase");
    private static final Set<String> RAW_TEXT=Set.of("script","textarea","title","xmp","iframe","noembed","noframes","noscript");
    private static final Pattern CHARSET=Pattern.compile("(?i)charset\\s*=\\s*['\"]?([^;\\s'\"]+)");
    private static final Pattern XML_ENCODING=Pattern.compile("(?i)^\\s*<\\?xml[^?]*\\bencoding\\s*=\\s*['\"]([^'\"]+)['\"]");
    private static final Pattern CSS_ENCODING=Pattern.compile("(?i)^@charset \"([^\"]+)\";");
    private static final Pattern REFRESH=Pattern.compile("(?is)^(\\s*[0-9]+(?:\\.[0-9]+)?\\s*;\\s*(?:url\\s*=\\s*)?)(.*)$");
    private NexusOfflineHtmlArchiveProjection(){}

    static boolean supported(String mime){
        return NexusOfflineHtmlPolicy.html(mime)||"text/css".equals(mime)||"image/svg+xml".equals(mime);
    }
    record Rendered(String charset,boolean changed,boolean unresolvedAbsolute){}
    interface SpaceCheck {void check()throws IOException;}
    static Rendered render(NexusOfflineHtmlMimeArchive.Part part,NexusOfflineHtmlMimeArchive archive,String host,File target,
            SpaceCheck check)throws IOException{
        boolean[] changed={false},unresolved={false};
        try(BufferedInputStream stream=new BufferedInputStream(new FileInputStream(part.file()),64*1024);
            FileOutputStream bytes=new FileOutputStream(target)){
            Encoding encoding=encoding(stream,part.mime(),part.charset());
            bytes.write(encoding.bom());
            CharsetDecoder decoder=encoding.charset().newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
            CharsetEncoder encoder=encoding.charset().newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
            try(Reader in=new InputStreamReader(stream,decoder);
                Writer out=new BufferedWriter(new OutputStreamWriter(new FilterOutputStream(bytes){
                    long written,checked;
                    private void progress(int n)throws IOException{written+=n;if(written-checked>=1L<<20){check.check();checked=written;}}
                    @Override public void write(int b)throws IOException{out.write(b);progress(1);}
                    @Override public void write(byte[] b,int o,int l)throws IOException{out.write(b,o,l);progress(l);}
                },encoder),32*1024)){
                Linker links=(url,base)->{
                    String replacement=archive.rewriteReference(part,url,host,base);
                    if(replacement!=null&&!replacement.equals(url))changed[0]=true;
                    else if(replacement==null){
                        String scheme=url.stripLeading().toLowerCase(Locale.ROOT);
                        if(scheme.startsWith("file:")||scheme.startsWith("cid:"))unresolved[0]=true;
                    }
                    return replacement;
                };
                project(part.mime(),in,out,links,archive.aliasBudget());out.flush();check.check();bytes.getFD().sync();
            }
            return new Rendered(encoding.charset().name(),changed[0],unresolved[0]);
        }
    }
    private record Encoding(Charset charset,byte[] bom){}
    private static Encoding encoding(BufferedInputStream in,String mime,String declared)throws IOException{
        in.mark(4096);
        byte[] prefix=in.readNBytes(1024);in.reset();
        String label=declared;int bom=0;
        if(prefix.length>=3&&(prefix[0]&255)==0xef&&(prefix[1]&255)==0xbb&&(prefix[2]&255)==0xbf){label="UTF-8";bom=3;}
        else if(prefix.length>=2&&(prefix[0]&255)==0xff&&(prefix[1]&255)==0xfe){label="UTF-16LE";bom=2;}
        else if(prefix.length>=2&&(prefix[0]&255)==0xfe&&(prefix[1]&255)==0xff){label="UTF-16BE";bom=2;}
        if(label==null||label.isBlank()){
            String ascii=new String(prefix,StandardCharsets.ISO_8859_1);
            Matcher xml=XML_ENCODING.matcher(ascii),css=CSS_ENCODING.matcher(ascii);
            if("text/css".equals(mime)&&css.find())label=css.group(1);
            else if(!"text/html".equals(mime)&&xml.find())label=xml.group(1);
            else if(NexusOfflineHtmlPolicy.html(mime)){
                for(var meta:Jsoup.parse(ascii).select("meta")){
                    if(meta.parents().stream().anyMatch(x->x.normalName().equals("template")))continue;
                    if(meta.hasAttr("charset"))label=meta.attr("charset");
                    else if(meta.attr("http-equiv").equalsIgnoreCase("content-type")){
                        Matcher found=CHARSET.matcher(meta.attr("content"));if(found.find())label=found.group(1);
                    }
                    if(label!=null&&!label.isBlank())break;
                }
            }
        }
        if(label==null||label.isBlank())label="UTF-8";
        if("text/html".equals(mime)&&bom==0){
            String normalized=label.trim().toLowerCase(Locale.ROOT);
            if(Set.of("iso-8859-1","iso_8859-1","latin1","latin-1","us-ascii","ascii").contains(normalized))label="windows-1252";
            if(Set.of("utf-16","utf-16le","utf-16be").contains(normalized))label="UTF-8";
        }
        try{
            Charset charset=Charset.forName(label.trim());byte[] marker=in.readNBytes(bom);
            return new Encoding(charset,marker);
        }catch(IllegalArgumentException unavailable){throw new IOException("Saved resource encoding cannot be projected",unavailable);}
    }

    /** Source syntax only, never a DOM, rendered-page scrape or script
     * evaluation. Large unmatched attributes/URLs pass through in full;
     * the URI budget bounds only speculative alias matching. */
    static void project(String mime,Reader in,Writer out,Linker links,int budget)throws IOException{
        if("text/css".equals(mime))css(new Cursor(in),out,links,budget);
        else if(NexusOfflineHtmlPolicy.html(mime)||"image/svg+xml".equals(mime))html(new Cursor(in),out,links,budget);
        else copy(in,out);
    }
    private static boolean ws(int c){return c==' '||c=='\t'||c=='\r'||c=='\n'||c=='\f';}
    private static boolean letter(int c){return c>='A'&&c<='Z'||c>='a'&&c<='z';}
    private static boolean asciiName(int c){return letter(c)||c>='0'&&c<='9'||c=='-'||c=='_'||c==':'||c=='.';}
    private static boolean attrEnd(int c){return c<0||ws(c)||c=='='||c=='>'||c=='/';}
    private static void copy(Reader in,Writer out)throws IOException{
        char[] chunk=new char[8192];for(int n;(n=in.read(chunk))!=-1;){active();if(n>0)out.write(chunk,0,n);}
    }
    private static void active()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Saved webpage projection cancelled");
    }
    private static final class Cursor extends Reader{
        private final PushbackReader in;private long read;
        Cursor(Reader source){in=new PushbackReader(new BufferedReader(source,32*1024),64);}
        @Override public int read()throws IOException{if((++read&8191L)==0L)active();return in.read();}
        int peek()throws IOException{int c=read();unread(c);return c;}
        void unread(int c)throws IOException{if(c!=-1)in.unread(c);}
        void unread(String text)throws IOException{if(!text.isEmpty())in.unread(text.toCharArray());}
        @Override public int read(char[] b,int off,int len)throws IOException{
            Objects.checkFromIndexSize(off,len,b.length);if(len==0)return 0;int n=0,c;
            while(n<len&&(c=read())!=-1)b[off+n++]=(char)c;return n==0?-1:n;
        }
        @Override public void close(){} // caller owns source
    }
    /** Streaming raw attribute value, bounded only by its actual delimiter.
     * The delimiter remains pending for the outer markup parser. */
    private static final class Attribute extends Reader{
        final Cursor in;final int quote;
        Attribute(Cursor in,int quote){this.in=in;this.quote=quote;}
        @Override public int read()throws IOException{
            int c=in.read();
            if(c==-1)return -1;
            if(quote!=0?c==quote:ws(c)||c=='>'){in.unread(c);return -1;}
            return c;
        }
        @Override public int read(char[] b,int o,int l)throws IOException{
            if(l==0)return 0;int n=0,c;while(n<l&&(c=read())!=-1)b[o+n++]=(char)c;return n==0?-1:n;
        }
        @Override public void close(){}
    }
    /** A resource token is retained only while it could match an admitted
     * alias. Beyond that working set, every character is copied unchanged
     * rather than truncating a giant data URI or attribute. */
    private static final class Token {
        final Writer out;final int budget;StringBuilder small=new StringBuilder();boolean spilled;
        Token(Writer out,int budget){this.out=out;this.budget=budget;}
        void add(int c)throws IOException{
            if(spilled){out.write(c);return;}
            if(small.length()>=budget){out.write(small.toString());small.setLength(0);spilled=true;out.write(c);}
            else small.append((char)c);
        }
        String text(){return spilled?null:small.toString();}
        void finish(String substituted)throws IOException{if(!spilled)out.write(substituted==null?small.toString():substituted);}
    }
    private static String identifier(Cursor in,int c,Writer out,boolean attribute)throws IOException{
        StringBuilder name=new StringBuilder();boolean longName=false;
        while(c!=-1&&(attribute?!attrEnd(c):asciiName(c))){
            out.write(c);if(name.length()<128)name.append((char)c);else longName=true;
            c=in.read();
        }
        in.unread(c);return longName?"":name.toString().toLowerCase(Locale.ROOT);
    }
    private static void html(Cursor in,Writer out,Linker links,int budget)throws IOException{
        for(int c;(c=in.read())!=-1;){
            out.write(c);if(c!='<')continue;
            int next=in.read();if(next<0)return;
            if(next=='!'){
                out.write(next);
                if(match(in,"--")){out.write("--");until(in,out,"-->","--!>");}
                else if(match(in,"[CDATA[")){out.write("[CDATA[");until(in,out,"]]>");}
                else declaration(in,out);
                continue;
            }
            if(next=='?'||next=='/'){out.write(next);declaration(in,out);continue;}
            if(!letter(next)){in.unread(next);continue;}
            String tag=identifier(in,next,out,false);
            if(tag.isEmpty()){declaration(in,out);continue;}
            boolean closed=false;
            while(!closed){
                c=in.read();if(c<0)return;
                if(c=='>'){out.write(c);closed=true;continue;}
                if(ws(c)||c=='/'){out.write(c);continue;}
                String attr=identifier(in,c,out,true);
                if(attr.isEmpty()){
                    // Invalid syntax or very long name: preserve the
                    // remaining tag and its quotes without interpretation.
                    declaration(in,out);closed=true;continue;
                }
                while(ws(in.peek()))out.write(in.read());
                if(in.peek()!='=')continue;
                out.write(in.read());while(ws(in.peek()))out.write(in.read());
                int quote=in.peek();
                if(quote=='\''||quote=='"')out.write(in.read());else quote=0;
                Attribute value=new Attribute(in,quote);
                if("style".equals(attr)){
                    // Entity decoding is local to this HTML attribute. CSS
                    // syntax and transformed addresses are re-escaped for
                    // the original quoted/unquoted attribute context.
                    css(new Cursor(new Entities(value)),new AttributeWriter(out,quote),links,budget);
                }else if("srcset".equals(attr)||"imagesrcset".equals(attr)){
                    srcset(new Cursor(new Entities(value)),new AttributeWriter(out,quote),links,budget);
                }else if(URL_ATTRIBUTES.contains(attr)||"meta".equals(tag)&&"content".equals(attr)){
                    Token token=new Token(out,budget);
                    for(int v;(v=value.read())!=-1;)token.add(v);
                    String raw=token.text(),replacement=null;
                    if(raw!=null){
                        String decoded=Parser.unescapeEntities(raw,true);
                        if("meta".equals(tag)&&"content".equals(attr))replacement=refresh(decoded,links);
                        else replacement=links.replace(decoded,"base".equals(tag)&&"href".equals(attr)||"xml:base".equals(attr));
                        if(replacement!=null)replacement=escapeAttribute(replacement,quote);
                    }
                    token.finish(replacement);
                }else copy(value,out);
                if(quote!=0&&in.peek()==quote)out.write(in.read());
            }
            if("plaintext".equals(tag)){copy(in,out);return;}
            if("style".equals(tag))css(new Cursor(new RawText(in,tag)),out,links,budget);
            else if(RAW_TEXT.contains(tag))copy(new RawText(in,tag),out);
        }
    }
    private static String refresh(String value,Linker links){
        Matcher m=REFRESH.matcher(value);if(!m.matches())return null;
        String link=m.group(2).strip();if(link.isEmpty())return null;
        char quote=link.charAt(0);boolean quoted=(quote=='"'||quote=='\'')&&link.length()>1&&link.charAt(link.length()-1)==quote;
        String replacement=links.replace(quoted?link.substring(1,link.length()-1):link,false);
        return replacement==null?null:m.group(1)+(quoted?quote+replacement+Character.toString(quote):replacement);
    }
    private static boolean match(Cursor in,String expected)throws IOException{
        StringBuilder seen=new StringBuilder();
        for(int i=0;i<expected.length();i++){
            int c=in.read();if(c>=0)seen.append((char)c);
            if(c!=expected.charAt(i)){in.unread(seen.toString());return false;}
        }
        return true;
    }
    private static void until(Cursor in,Writer out,String... endings)throws IOException{
        int max=0;for(String x:endings)max=Math.max(max,x.length());
        StringBuilder tail=new StringBuilder();
        for(int c;(c=in.read())!=-1;){
            out.write(c);tail.append((char)c);if(tail.length()>max)tail.deleteCharAt(0);
            for(String ending:endings)if(tail.toString().endsWith(ending))return;
        }
    }
    private static void declaration(Cursor in,Writer out)throws IOException{
        int quote=0;
        for(int c;(c=in.read())!=-1;){
            out.write(c);if(quote!=0){if(c==quote)quote=0;}else if(c=='\''||c=='"')quote=c;else if(c=='>')return;
        }
    }
    private static final class RawText extends Reader{
        final Cursor input;final String name;
        RawText(Cursor input,String name){this.input=input;this.name=name;}
        @Override public int read()throws IOException{
            int c=input.read();if(c!='<')return c;
            StringBuilder look=new StringBuilder();int next=input.read();
            if(next>=0)look.append((char)next);
            if(next!='/'){input.unread(look.toString());return c;}
            boolean closing=true;
            for(int i=0;i<name.length();i++){
                next=input.read();if(next>=0)look.append((char)next);
                if(Character.toLowerCase(next)!=name.charAt(i)){closing=false;break;}
            }
            if(closing){
                next=input.read();if(next>=0)look.append((char)next);
                closing=next=='>'||next=='/'||ws(next);
            }
            if(closing){input.unread("<"+look);return -1;}
            input.unread(look.toString());return c;
        }
        @Override public int read(char[] b,int o,int l)throws IOException{
            if(l==0)return 0;int n=0,c;while(n<l&&(c=read())!=-1)b[o+n++]=(char)c;return n==0?-1:n;
        }
        @Override public void close(){}
    }
    private static final class Entities extends Reader{
        final PushbackReader input;String output="";int offset;
        Entities(Reader input){this.input=new PushbackReader(input,2);}
        @Override public int read()throws IOException{
            if(offset<output.length())return output.charAt(offset++);
            int c=input.read();if(c!='&')return c;
            StringBuilder entity=new StringBuilder("&");
            // Named HTML entities have a finite spelling; overlong input
            // remains literal. The remaining bytes are still read normally.
            boolean equalsAfter=false;
            while(entity.length()<64){
                int n=input.read();if(n=='#'||letter(n)||n>='0'&&n<='9'){entity.append((char)n);continue;}
                if(n==';')entity.append(';');else if(n!=-1){equalsAfter=n=='=';input.unread(n);}break;
            }
            output=equalsAfter&&!entity.toString().startsWith("&#")?entity.toString():Parser.unescapeEntities(entity.toString(),true);offset=0;
            return output.isEmpty()?read():output.charAt(offset++);
        }
        @Override public int read(char[] b,int o,int l)throws IOException{if(l==0)return 0;int n=0,c;while(n<l&&(c=read())!=-1)b[o+n++]=(char)c;return n==0?-1:n;}
        @Override public void close(){}
    }
    private static final class AttributeWriter extends Writer{
        final Writer outer;final int quote;
        AttributeWriter(Writer outer,int quote){this.outer=outer;this.quote=quote;}
        @Override public void write(int c)throws IOException{
            if(c=='&')outer.write("&amp;");
            else if(c=='<')outer.write("&lt;");
            else if(c==quote&&quote!=0||quote==0&&(ws(c)||c=='"'||c=='\''||c=='>'||c=='='||c=='`'))
                outer.write("&#"+c+";");
            else outer.write(c);
        }
        @Override public void write(char[] b,int o,int l)throws IOException{for(int i=0;i<l;i++)write(b[o+i]);}
        @Override public void flush()throws IOException{outer.flush();}
        @Override public void close(){}
    }
    private static String escapeAttribute(String value,int quote)throws IOException{
        StringWriter result=new StringWriter();
        new AttributeWriter(result,quote).write(value);return result.toString();
    }
    private static void srcset(Cursor in,Writer out,Linker links,int budget)throws IOException{
        while(true){
            int c=in.read();if(c<0)return;
            if(ws(c)||c==','){out.write(c);continue;}
            Token url=new Token(out,budget);boolean trailingComma=false;
            while(c>=0&&!ws(c)){url.add(c);trailingComma=c==',';c=in.read();}
            String raw=url.text(),replacement=null;
            if(raw!=null){
                int tail=raw.length();while(tail>0&&raw.charAt(tail-1)==',')tail--;
                replacement=links.replace(raw.substring(0,tail),false);
                if(replacement!=null)replacement+=raw.substring(tail);
            }
            url.finish(replacement);in.unread(c);
            if(trailingComma)continue;
            int parentheses=0;
            while((c=in.read())!=-1){
                out.write(c);
                if(c=='(')parentheses++;
                else if(c==')'&&parentheses>0)parentheses--;
                else if(c==','&&parentheses==0)break;
            }
            if(c<0)return;
        }
    }
    private static boolean ident(int c){return asciiName(c)&&c!=':'&&c!='.'||c>=128;}
    private static String cssIdentifier(Cursor in,int first,Writer out)throws IOException{
        StringBuilder small=new StringBuilder();int c=first;
        while(c>=0&&(ident(c)||c=='\\')){
            out.write(c);if(small.length()<128)small.append((char)c);
            if(c=='\\'){
                int escaped=in.read();if(escaped>=0){out.write(escaped);if(small.length()<128)small.append((char)escaped);
                    if(Character.digit(escaped,16)>=0){
                        for(int i=1;i<6&&Character.digit(in.peek(),16)>=0;i++){int n=in.read();out.write(n);if(small.length()<128)small.append((char)n);}
                        if(ws(in.peek())){int n=in.read();out.write(n);if(small.length()<128)small.append((char)n);}
                    }
                }
            }
            c=in.read();
        }
        in.unread(c);return small.length()>=128?"":cssUnescape(small.toString()).toLowerCase(Locale.ROOT);
    }
    private static void css(Cursor in,Writer out,Linker links,int budget)throws IOException{
        boolean importString=false;ArrayDeque<Boolean> functions=new ArrayDeque<>();boolean imageSetPending=false;
        for(int c;(c=in.read())!=-1;){
            if(ws(c)){out.write(c);continue;}
            if(c=='/'&&in.peek()=='*'){out.write(c);out.write(in.read());until(in,out,"*/");continue;}
            if(c=='@'){
                out.write(c);int next=in.read();if(next<0)return;
                String name=cssIdentifier(in,next,out);importString="import".equals(name);imageSetPending=false;continue;
            }
            if(c=='\''||c=='"'){
                out.write(c);
                boolean url=importString||!functions.isEmpty()&&functions.peek();
                if(url)cssValue(in,out,links,budget,c,true);else cssString(in,out,c);
                importString=false;imageSetPending=false;continue;
            }
            if(ident(c)||c=='\\'){
                String name=cssIdentifier(in,c,out);
                if("url".equals(name)){
                    while(ws(in.peek()))out.write(in.read());
                    if(in.peek()=='('){
                        out.write(in.read());while(ws(in.peek()))out.write(in.read());
                        int quote=in.peek();
                        if(quote=='\''||quote=='"'){out.write(in.read());cssValue(in,out,links,budget,quote,true);functions.push(false);}
                        else cssValue(in,out,links,budget,')',false);
                        importString=false;imageSetPending=false;continue;
                    }
                }
                imageSetPending="image-set".equals(name)||"-webkit-image-set".equals(name);
                importString=false;continue;
            }
            out.write(c);
            if(c=='('){functions.push(imageSetPending);imageSetPending=false;}
            else if(c==')'){if(!functions.isEmpty())functions.pop();imageSetPending=false;}
            else if(c!=';')imageSetPending=false;
            importString=false;
        }
    }
    private static void cssString(Cursor in,Writer out,int quote)throws IOException{
        boolean escape=false;
        for(int c;(c=in.read())!=-1;){
            out.write(c);if(escape){escape=false;continue;}
            if(c=='\\'){escape=true;continue;}if(c==quote)return;
        }
    }
    private static void cssValue(Cursor in,Writer out,Linker links,int budget,int end,boolean quoted)throws IOException{
        Token token=new Token(out,budget);boolean escape=false;int c;
        while((c=in.read())!=-1){
            if(!escape&&c==end){break;}
            token.add(c);
            if(escape)escape=false;else if(c=='\\')escape=true;
        }
        String raw=token.text(),replacement=null;
        if(raw!=null&&c==end){
            String decoded=cssUnescape(quoted?raw:raw.strip());
            replacement=links.replace(decoded,false);
            if(replacement!=null){
                if(quoted)replacement=escapeCss(replacement,end);
                else replacement="\""+escapeCss(replacement,'"')+"\"";
            }
        }
        token.finish(replacement);if(c==end)out.write(c);
    }
    private static String escapeCss(String value,int quote){
        StringBuilder result=new StringBuilder();for(int i=0;i<value.length();i++){
            char c=value.charAt(i);if(c==quote||c=='\\')result.append('\\');result.append(c);
        }return result.toString();
    }
    private static String cssUnescape(String text){
        StringBuilder out=new StringBuilder();int i=0;
        while(i<text.length()){
            char c=text.charAt(i++);if(c!='\\'||i>=text.length()){out.append(c);continue;}
            c=text.charAt(i++);
            if(c=='\n'||c=='\f')continue;
            if(c=='\r'){if(i<text.length()&&text.charAt(i)=='\n')i++;continue;}
            int digit=Character.digit(c,16);
            if(digit<0){out.append(c);continue;}
            int value=digit,count=1;
            while(i<text.length()&&count<6&&(digit=Character.digit(text.charAt(i),16))>=0){value=value*16+digit;i++;count++;}
            if(i<text.length()&&ws(text.charAt(i))){char space=text.charAt(i++);if(space=='\r'&&i<text.length()&&text.charAt(i)=='\n')i++;}
            if(value==0||value>0x10ffff||value>=0xd800&&value<=0xdfff)value=0xfffd;
            out.appendCodePoint(value);
        }
        return out.toString();
    }
}
