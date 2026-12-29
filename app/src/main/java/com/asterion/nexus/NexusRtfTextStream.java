package com.asterion.nexus;

import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;

/** Passive streaming RTF body-text projection, not a rich RTF layout editor.
 * Group-scoped Unicode fallback, legacy code pages, literal escapes and
 * paragraphs are interpreted. Pictures, embedded objects, definitions,
 * hidden destinations and field instructions are never executed or rendered.
 * No document-sized regular expression or source string is required. */
final class NexusRtfTextStream {
    interface TextSink { void write(String text)throws IOException; }
    private static final Set<String> DESTINATIONS=Set.of(
        "fonttbl","colortbl","stylesheet","info","pict","object","objdata","datastore","themedata","colorschememapping",
        "listtable","listoverridetable","listpicture","revtbl","rsidtbl","filetbl","generator","xmlnstbl","mmathpr",
        "fldinst","datafield","private","annotation","atnauthor","atnid","atnparent","atnref","atntime","docvar",
        "header","headerl","headerr","headerf","footer","footerl","footerr","footerf","footnote","endnote",
        "nonshppict","shppict","shp","shpinst","shprslt","pntext","listtext","bkmkstart","bkmkend");
    private static final class State{
        Charset encoding;long uc=1;boolean skipped,hidden,first=true,star;
        State(Charset encoding){this.encoding=encoding;}
        State(State s){encoding=s.encoding;uc=s.uc;skipped=s.skipped;hidden=s.hidden;}
    }
    private final PushbackInputStream input;
    private final TextSink output;
    private final ArrayDeque<State> stack=new ArrayDeque<>();
    private State state;
    private boolean header,ended;
    private long fallback;
    // The byte decoder retains a partial multibyte character between
    // fixed-size chunks and across adjacent literal/hex byte escapes.
    private final ByteBuffer bytes=ByteBuffer.allocate(8192);
    private final CharBuffer chars=CharBuffer.allocate(8192);
    private CharsetDecoder decoder;
    private NexusRtfTextStream(InputStream input,TextSink output){
        this.input=new PushbackInputStream(new BufferedInputStream(input,64*1024),1);this.output=output;
    }
    static void project(InputStream input,TextSink output)throws IOException {new NexusRtfTextStream(input,output).parse();}
    private static Charset encoding(long page)throws IOException{
        if(page<=0||page>Integer.MAX_VALUE)throw new IOException("Invalid RTF code page");
        String name=page==65001?"UTF-8":page==10000?"x-MacRoman":page==437?"IBM437":page==850?"IBM850":
            page==932?"windows-31j":page==936?"GBK":page==949?"x-windows-949":page==950?"Big5":"windows-"+page;
        try{return Charset.forName(name);}catch(IllegalArgumentException unavailable){throw new IOException("Unsupported RTF code page "+page,unavailable);}
    }
    private boolean visible(){return state!=null&&!state.skipped&&!state.hidden;}
    private void decoder() {
        if(decoder==null)decoder=state.encoding.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
    }
    private void flush(boolean end)throws IOException{
        if(decoder==null)return;
        bytes.flip();
        while(true){
            CoderResult result=decoder.decode(bytes,chars,end);emitChars();
            if(result.isError())result.throwException();if(!result.isOverflow())break;
        }
        bytes.compact();
        if(end){
            if(bytes.position()!=0)throw new IOException("Incomplete RTF encoded character");
            while(true){CoderResult result=decoder.flush(chars);emitChars();if(result.isError())result.throwException();if(!result.isOverflow())break;}
            decoder=null;
        }
    }
    private void emitChars()throws IOException {
        chars.flip();if(chars.hasRemaining())output.write(chars.toString());chars.clear();
    }
    private boolean consumeFallback(){if(fallback<=0)return false;fallback--;return true;}
    private void literal(int value)throws IOException{
        if(consumeFallback()||!visible())return;decoder();if(!bytes.hasRemaining())flush(false);
        if(!bytes.hasRemaining())throw new IOException("RTF code page cannot make progress");bytes.put((byte)value);
    }
    private void text(String value,boolean fallbackToken)throws IOException{
        flush(true);if(fallbackToken&&consumeFallback())return;if(visible())output.write(value);
    }
    private static boolean letter(int b){return b>='a'&&b<='z'||b>='A'&&b<='Z';}
    private static boolean digit(int b){return b>='0'&&b<='9';}
    private int get()throws IOException{return input.read();}
    private void parse()throws IOException{
        int token;long steps=0;
        while((token=get())!=-1){
            if((++steps&8191)==0)NexusSpreadsheetStream.active();
            if(ended){if(token!=' '&&token!='\r'&&token!='\n'&&token!='\t')throw new IOException("Unexpected bytes after RTF root");continue;}
            if(token=='{'){
                flush(true);fallback=0;
                if(state==null){if(header)throw new IOException("Unexpected RTF root");state=new State(encoding(1252));}
                else {
                    // Structural nesting spends real heap, not a permanent
                    // document or group-count limit.
                    Runtime r=Runtime.getRuntime();if((stack.size()&1023)==0&&r.maxMemory()-r.totalMemory()+r.freeMemory()<4L*1024*1024)
                        throw new IOException("Not enough working memory for RTF group nesting");
                    stack.push(state);state=new State(state);
                }
            }else if(token=='}'){
                if(state==null)throw new IOException("Unbalanced RTF group");flush(true);fallback=0;
                if(stack.isEmpty()){if(!header)throw new IOException("Missing RTF header");state=null;ended=true;}
                else state=stack.pop();
            }else if(state==null){
                if(token!=' '&&token!='\r'&&token!='\n'&&token!='\t')throw new IOException("Missing RTF group");
            }else if(token=='\\'){
                control();
            }else if(token=='\r'||token=='\n'){
                // Physical line wraps are not document paragraph breaks.
            }else{
                if(!header)throw new IOException("Missing RTF version");
                state.first=false;literal(token);
            }
        }
        flush(true);if(!ended||state!=null||!stack.isEmpty())throw new IOException("Incomplete RTF document");
    }
    private void control()throws IOException{
        int first=get();if(first<0)throw new IOException("Incomplete RTF escape");
        if(first=='\''){
            int a=Character.digit(get(),16),b=Character.digit(get(),16);if(a<0||b<0)throw new IOException("Invalid RTF byte escape");
            state.first=false;literal(a*16+b);return;
        }
        if(!letter(first)){
            switch(first){
                case '*' -> {if(state.first)state.star=true;else throw new IOException("Misplaced RTF destination marker");}
                case '\\','{','}' -> {state.first=false;literal(first);}
                case '~' -> text("\u00a0",true);
                case '_' -> text("\u2011",true);
                case '-' -> text("\u00ad",true);
                case '\r','\n' -> text("\n",true);
                default -> { /* Unknown control symbols do not contribute text. */ }
            }
            return;
        }
        StringBuilder name=new StringBuilder();int next=first;
        while(letter(next)){
            // RTF control word syntax allows at most 32 alphabetic
            // characters. Reject malformed syntax, don't truncate it.
            if(name.length()==32)throw new IOException("Invalid RTF control word");
            name.append((char)next);next=get();
        }
        boolean negative=next=='-';if(negative)next=get();
        Long n=null;if(digit(next)){
            long value=0;do{try{value=Math.addExact(Math.multiplyExact(value,10),next-'0');}
                catch(ArithmeticException e){throw new IOException("Invalid RTF control parameter",e);}next=get();}while(digit(next));
            n=negative?-value:value;
        }else if(negative)throw new IOException("Missing RTF control parameter");
        if(next!=-1&&next!=' ')input.unread(next);
        String word=name.toString();
        if(!header){
            if(!stack.isEmpty()||!state.first||!word.equals("rtf")||n==null||n<1)throw new IOException("Missing RTF version");
            header=true;
        }
        if(state.first){
            if(state.star||DESTINATIONS.contains(word)){flush(true);state.skipped=true;}
            state.first=false;
        }
        if(word.equals("bin")){
            if(n==null||n<0)throw new IOException("Invalid RTF binary extent");
            flush(true);byte[] block=new byte[8192];long remain=n;
            while(remain>0){NexusSpreadsheetStream.active();int read=input.read(block,0,(int)Math.min(remain,block.length));if(read<=0)throw new IOException("Incomplete RTF binary extent");remain-=read;}
            return;
        }
        if(state.skipped)return;
        switch(word){
            case "ansi" -> {flush(true);state.encoding=encoding(1252);}
            case "mac" -> {flush(true);state.encoding=encoding(10000);}
            case "pc" -> {flush(true);state.encoding=encoding(437);}
            case "pca" -> {flush(true);state.encoding=encoding(850);}
            case "ansicpg" -> {if(n==null)throw new IOException("Missing RTF code page");flush(true);state.encoding=encoding(n);}
            case "uc" -> {if(n==null||n<0)throw new IOException("Invalid RTF Unicode fallback extent");state.uc=n;}
            case "u" -> {
                if(n==null||n<Short.MIN_VALUE||n>65535)throw new IOException("Invalid RTF Unicode code unit");
                text(String.valueOf((char)(long)n),false);fallback=state.uc;
            }
            case "v" -> {flush(true);state.hidden=n==null||n!=0;}
            case "plain" -> {flush(true);state.hidden=false;}
            case "par","line","page","sect","row","nestrow" -> text("\n",true);
            case "tab","cell","nestcell" -> text("\t",true);
            case "emdash" -> text("\u2014",true);
            case "endash" -> text("\u2013",true);
            case "bullet" -> text("\u2022",true);
            case "lquote" -> text("\u2018",true);
            case "rquote" -> text("\u2019",true);
            case "ldblquote" -> text("\u201c",true);
            case "rdblquote" -> text("\u201d",true);
            case "enspace" -> text("\u2002",true);
            case "emspace" -> text("\u2003",true);
            case "qmspace" -> text("\u2005",true);
            default -> { /* Formatting and unsupported destinations are not layout claims. */ }
        }
    }
}
