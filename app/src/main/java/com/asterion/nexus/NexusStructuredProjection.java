package com.asterion.nexus;

import java.io.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.*;
import org.xml.sax.ext.DefaultHandler2;

/**
 * Read-only, forward-only projection of an original. Values are not inferred
 * from field names: a presentation can interpret structure, but the original
 * spelling, ordering, coordinates, null and empty-value distinctions remain.
 * Chunks are presentation units, never limits on the admitted source.
 */
final class NexusStructuredProjection {
    enum Format { JSON, JSONL, XML, YAML, TOML, INI, CSV, TSV, TEXT, SQLITE }
    enum Kind { OBJECT, ARRAY, END, FIELD, STRING, NUMBER, BOOLEAN, NULL, EMPTY, TEXT, ATTRIBUTE,
        COMMENT, EXPRESSION, ROW, SCHEMA, BINARY, NOTICE }
    record Position(long offset, long line, long column) {
        String display(){return line>0?"Line "+line+", column "+Math.max(1,column):offset>=0?"Character "+offset:"Logical location";}
    }
    record Fact(String path,String label,Kind kind,String value,Position source,int part,boolean last) {
        boolean structural(){return kind==Kind.OBJECT||kind==Kind.ARRAY||kind==Kind.ROW||kind==Kind.END;}
        String displayLabel(){return humanLabel(label);}
    }
    @FunctionalInterface interface Sink { void accept(Fact fact) throws IOException; }
    static final int CHUNK=8192;
    private static final Pattern NUMBER=Pattern.compile("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?");
    private static final Pattern DECIMAL=Pattern.compile("[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?");
    private NexusStructuredProjection(){}

    static Format resolve(String mime,String name){
        String n=name==null?"":name.toLowerCase(Locale.ROOT);
        String ext=n.substring(n.lastIndexOf('.')+1);
        Format format=switch(ext){
            case "json" -> Format.JSON;
            case "jsonl","ndjson" -> Format.JSONL;
            case "xml" -> Format.XML;
            case "yaml","yml" -> Format.YAML;
            case "toml" -> Format.TOML;
            case "ini","properties","cfg","conf" -> Format.INI;
            case "csv" -> Format.CSV;
            case "tsv","tab" -> Format.TSV;
            case "log" -> Format.TEXT;
            case "db","db3","sqlite","sqlite3" -> Format.SQLITE;
            default -> null;
        };
        String normalized=mime==null?"":mime.toLowerCase(Locale.ROOT).split(";",2)[0].trim();
        Format typed=switch(normalized){
            case "application/json","text/json" -> Format.JSON;
            case "application/x-ndjson","application/jsonl" -> Format.JSONL;
            case "application/xml","text/xml" -> Format.XML;
            case "application/yaml","application/x-yaml","text/yaml","text/x-yaml" -> Format.YAML;
            case "application/toml","text/toml","text/x-toml" -> Format.TOML;
            case "text/x-log" -> Format.TEXT;
            case "text/x-ini","application/x-ini" -> Format.INI;
            case "text/csv" -> Format.CSV;
            case "text/tab-separated-values" -> Format.TSV;
            case "application/vnd.sqlite3","application/x-sqlite3" -> Format.SQLITE;
            default -> null;
        };
        if(typed!=null)return typed;
        // A filename alone must not replace a concrete contradictory media
        // handler. Generic SAF and plain-text MIME may defer to the suffix.
        return normalized.isEmpty()||normalized.equals("text/plain")||normalized.equals("application/octet-stream")||
            normalized.equals("*/*")||
            normalized.equals("text/*")||normalized.equals("application/*")||
            normalized.equals("application/vnd.ms-excel")&&format==Format.CSV?format:null;
    }

    /** Source positions count original decoded UTF-16 code units; line/column
     * numbers preserve CR, LF and CRLF without normalizing source text. */
    private static final class SyntaxException extends IOException { private static final long serialVersionUID=1L; SyntaxException(String message){super(message);} }
    private static final class Input {
        final Reader reader;
        final BooleanSupplier cancelled;
        int next=-2;
        long offset,line=1,column=1;
        boolean cr;
        Input(Reader reader,BooleanSupplier cancelled){this.reader=reader;this.cancelled=cancelled;}
        Position position(){return new Position(offset,line,column);}
        int peek() throws IOException {if(next==-2)next=reader.read();return next;}
        int read() throws IOException {
            if((offset&1023)==0&&(cancelled.getAsBoolean()||Thread.currentThread().isInterrupted()))throw new InterruptedIOException("Structured inspection cancelled");
            int c=peek();next=-2;
            if(c<0)return c;
            offset++;
            if(c=='\r'){line++;column=1;cr=true;}
            else if(c=='\n'){if(!cr)line++;column=1;cr=false;}
            else{column++;cr=false;}
            return c;
        }
        void expect(int c)throws IOException{if(read()!=c)throw error("Expected "+(char)c);}
        SyntaxException error(String message){return new SyntaxException(message+" at "+position().display());}
        void whitespace()throws IOException{while(peek()==' '||peek()=='\r'||peek()=='\n'||peek()=='\t')read();}
    }
    static String humanLabel(String label){
        if(label==null||label.isEmpty())return "(empty key)";
        String s=label.replaceAll("([a-z0-9])([A-Z])","$1 $2").replace('_',' ').replace('-',' ').trim();
        if(s.isEmpty())return label;
        return Character.toUpperCase(s.charAt(0))+s.substring(1);
    }
    private static String child(String parent,String name){
        return parent+"/"+name.replace("~","~0").replace("/","~1");
    }
    private static void one(Sink out,String path,String label,Kind k,String value,Position pos)throws IOException{
        parts(out,path,label,k,value,pos);
    }
    private static void parts(Sink out,String path,String label,Kind k,String value,Position pos)throws IOException{
        if(value.isEmpty()){out.accept(new Fact(path,label,k,"",pos,1,true));return;}
        int part=1;
        for(int at=0;at<value.length();){
            int end=Math.min(value.length(),at+CHUNK);
            if(end<value.length()&&Character.isHighSurrogate(value.charAt(end-1)))end++;
            out.accept(new Fact(path,label,k,value.substring(at,end),pos,part++,end==value.length()));
            at=end;
        }
    }
    static void parse(Format format,Reader source,Sink out,BooleanSupplier cancelled)throws Exception{
        Reader buffered=source instanceof BufferedReader?source:new BufferedReader(source,32*1024);
        if(format==Format.XML){xml(buffered,out,cancelled);return;}
        Input in=new Input(buffered,cancelled);
        if(in.peek()==0xfeff)in.read();
        switch(format){
            case JSON -> json(in,out,"","Document");
            case JSONL -> jsonLines(in,out);
            case CSV,TSV -> delimited(in,out,format==Format.CSV?',':'\t');
            case YAML,TOML,INI,TEXT -> lines(in,out,format);
            default -> throw new IOException("SQLite requires the read-only database source adapter");
        }
    }

    private static final class Frame {
        final String path,label;
        final boolean object;
        long index;
        int state=0; // 0 first; 1 after value; 2 value required after comma
        Frame(String path,String label,boolean object){this.path=path;this.label=label;this.object=object;}
    }
    private static void jsonLines(Input parent,Sink out)throws IOException{
        long entry=0;
        while(parent.peek()>=0){
            Position start=parent.position();
            // The child cannot consume a subsequent record, including on an
            // unfinished string/object. Failures are scoped to this record.
            Reader line=new Reader(){
                @Override public int read(char[] chars,int off,int len)throws IOException{
                    if(len==0)return 0;
                    int n=0;
                    while(n<len){int c=parent.peek();if(c<0||c=='\r'||c=='\n')break;chars[off+n++]=(char)parent.read();}
                    return n==0?-1:n;
                }
                @Override public void close(){}
            };
            Input in=new Input(new BufferedReader(line,4096),parent.cancelled);
            in.offset=start.offset();in.line=start.line();in.column=start.column();
            String path="/"+entry,label="Record "+(entry+1);
            in.whitespace();
            one(out,path,label,Kind.ROW,"",start);
            if(in.peek()<0)one(out,path,label,Kind.NOTICE,"Blank JSONL record; no JSON value.",start);
            else try{json(in,out,path,label);}
            catch(SyntaxException malformed){
                one(out,path,label,Kind.NOTICE,"Malformed JSONL record: "+malformed.getMessage()+". Later records continue independently.",start);
            }
            // Any bytes already read into the child are already captured by
            // the parent. Drain the unconsumed portion of this one record.
            while(parent.peek()>=0&&parent.peek()!='\r'&&parent.peek()!='\n')parent.read();
            if(parent.peek()=='\r'){parent.read();if(parent.peek()=='\n')parent.read();}
            else if(parent.peek()=='\n')parent.read();
            entry++;
        }
    }
    private static void json(Input in,Sink out,String root,String rootLabel)throws IOException{
        Deque<Frame> stack=new ArrayDeque<>();
        in.whitespace();
        if(in.peek()<0)throw in.error("No JSON value");
        value(in,out,stack,root,rootLabel);
        while(!stack.isEmpty()){
            Frame f=stack.peek();
            in.whitespace();
            int c=in.peek(),end=f.object?'}':']';
            if(f.state==1){
                if(c==end){Position p=in.position();in.read();one(out,f.path,f.label,Kind.END,"",p);stack.pop();continue;}
                in.expect(',');f.state=2;in.whitespace();c=in.peek();
            }
            if(c==end&&f.state==0){Position p=in.position();in.read();one(out,f.path,f.label,Kind.END,"",p);stack.pop();continue;}
            String label,path;
            if(f.object){
                Position keyPos=in.position();
                if(c!='"')throw in.error("Object key must be quoted");
                label=key(in);
                path=child(f.path,label);
                one(out,path,label,Kind.FIELD,label,keyPos);
                in.whitespace();in.expect(':');in.whitespace();
            }else{label="Item "+(f.index+1);path=child(f.path,Long.toString(f.index));f.index++;}
            f.state=1;
            value(in,out,stack,path,label);
        }
        in.whitespace();
        if(in.peek()>=0)throw in.error("Unexpected content after JSON document");
    }
    private static void value(Input in,Sink out,Deque<Frame> stack,String path,String label)throws IOException{
        Position p=in.position();int c=in.peek();
        if(c=='{'||c=='['){
            in.read();boolean map=c=='{';
            one(out,path,label,map?Kind.OBJECT:Kind.ARRAY,"",p);
            stack.push(new Frame(path,label,map));
        }else if(c=='"'){
            in.read();StringBuilder b=new StringBuilder(CHUNK+2);int part=1;
            Position chunk=p;
            while(in.peek()!='"'){
                if(in.peek()<0)throw in.error("Unterminated string");
                appendStringChar(in,b);
                if(b.length()>=CHUNK&&!Character.isHighSurrogate(b.charAt(b.length()-1))){
                    if(in.peek()=='"')break;
                    out.accept(new Fact(path,label,Kind.STRING,b.toString(),chunk,part++,false));b.setLength(0);chunk=in.position();
                }
            }
            in.expect('"');
            out.accept(new Fact(path,label,Kind.STRING,b.toString(),chunk,part,true));
        }else if(c=='t'||c=='f'||c=='n'){
            String expected=c=='t'?"true":c=='f'?"false":"null";
            for(int i=0;i<expected.length();i++)in.expect(expected.charAt(i));
            one(out,path,label,c=='n'?Kind.NULL:Kind.BOOLEAN,expected,p);
        }else if(c=='-'||c>='0'&&c<='9'){
            // Validate number syntax incrementally while retaining exact
            // decimal/exponent spelling; never convert it to floating point.
            StringBuilder b=new StringBuilder(CHUNK);
            int state=0,part=1;
            Position chunk=p;
            while((c=in.peek())>=0){
                int ns=numberState(state,c);
                if(ns<0)break;
                state=ns;b.append((char)in.read());
                if(b.length()>=CHUNK){
                    if(numberState(state,in.peek())<0)break;
                    out.accept(new Fact(path,label,Kind.NUMBER,b.toString(),chunk,part++,false));b.setLength(0);chunk=in.position();
                }
            }
            if(!(state==2||state==3||state==5||state==8))throw in.error("Invalid number");
            out.accept(new Fact(path,label,Kind.NUMBER,b.toString(),chunk,part,true));
        }else throw in.error("Expected JSON value");
    }
    private static int numberState(int s,int c){
        boolean digit=c>='0'&&c<='9';
        return switch(s){
            case 0 -> c=='-'?1:c=='0'?2:c>='1'&&c<='9'?3:-1;
            case 1 -> c=='0'?2:c>='1'&&c<='9'?3:-1;
            case 2 -> c=='.'?4:c=='e'||c=='E'?6:-1;
            case 3 -> digit?3:c=='.'?4:c=='e'||c=='E'?6:-1;
            case 4 -> digit?5:-1;
            case 5 -> digit?5:c=='e'||c=='E'?6:-1;
            case 6 -> c=='+'||c=='-'?7:digit?8:-1;
            case 7,8 -> digit?8:-1;
            default -> -1;
        };
    }
    private static String key(Input in)throws IOException{
        in.expect('"');StringBuilder b=new StringBuilder();
        while(in.peek()!='"'){if(in.peek()<0)throw in.error("Unterminated key");appendStringChar(in,b);}
        in.expect('"');return b.toString();
    }
    private static void appendStringChar(Input in,StringBuilder b)throws IOException{
        int c=in.read();
        if(c=='\\'){
            c=in.read();
            switch(c){
                case '"','\\','/' -> b.append((char)c);
                case 'b' -> b.append('\b');
                case 'f' -> b.append('\f');
                case 'n' -> b.append('\n');
                case 'r' -> b.append('\r');
                case 't' -> b.append('\t');
                case 'u' -> {
                    int n=0;
                    for(int i=0;i<4;i++){int x=Character.digit(in.read(),16);if(x<0)throw in.error("Invalid Unicode escape");n=n*16+x;}
                    b.append((char)n);
                }
                default -> throw in.error("Invalid escape");
            }
        }else{
            if(c>=0&&c<32)throw in.error("Unescaped control character");
            b.append((char)c);
        }
    }

    private static void delimited(Input in,Sink out,char separator)throws IOException{
        long row=0;
        while(in.peek()>=0){
            String parent="/"+row;
            one(out,parent,"Row "+(row+1),Kind.ROW,"",in.position());
            long col=0;
            while(true){
                Position p=in.position(),chunk=p;
                String label="Column "+(++col),path=child(parent,Long.toString(col-1));
                boolean quoted=in.peek()=='"';
                if(quoted)in.read();
                StringBuilder b=new StringBuilder(CHUNK+2);int part=1;
                boolean closed=!quoted;
                while(in.peek()>=0){
                    int c=in.peek();
                    if(quoted){
                        if(c=='"'){
                            in.read();
                            if(in.peek()=='"'){in.read();b.append('"');}
                            else{closed=true;break;}
                        }else b.append((char)in.read());
                    }else{
                        if(c==separator||c=='\r'||c=='\n')break;
                        if(c=='"')throw in.error("Unquoted quote in cell");
                        b.append((char)in.read());
                    }
                    if(b.length()>=CHUNK&&!Character.isHighSurrogate(b.charAt(b.length()-1))){
                        int after=in.peek();
                        if(after<0||(!quoted&&(after==separator||after=='\r'||after=='\n')))continue;
                        out.accept(new Fact(path,label,Kind.STRING,b.toString(),chunk,part++,false));b.setLength(0);chunk=in.position();
                    }
                }
                if(!closed)throw in.error("Unterminated quoted cell");
                out.accept(new Fact(path,label,part==1&&b.isEmpty()?Kind.EMPTY:Kind.STRING,b.toString(),chunk,part,true));
                int c=in.peek();
                if(c==separator){in.read();continue;}
                if(c=='\r'||c=='\n'){in.read();if(c=='\r'&&in.peek()=='\n')in.read();break;}
                if(c<0)break;
                throw in.error("Unexpected characters after quoted cell");
            }
            row++;
        }
    }

    private record Level(int indent,String path,boolean indentlessSequence){}
    private record LiteralBlock(int parentIndent,String path){}
    private record ExplicitYamlKey(int indent,String entry){}
    private static void lines(Input in,Sink out,Format format)throws IOException{
        Deque<Level> levels=new ArrayDeque<>();
        String section="";LiteralBlock block=null;
        Map<List<String>,String> tableInstances=new LinkedHashMap<>();
        Map<String,Anchor> anchors=new LinkedHashMap<>();
        Map<String,ExplicitYamlKey> explicitKeys=new HashMap<>();
        // Non-JSON syntaxes are not assigned types unless their source form
        // is unambiguous. Tags, references, multiline/flow expressions and
        // unknown grammar remain exact source expressions, not fabricated values.
        if(format==Format.YAML||format==Format.TOML||format==Format.INI)
            one(out,"","Interpretation",Kind.NOTICE,"Recognised nested structures are presented with exact source positions; unresolved expressions remain literal.",new Position(-1,-1,-1));
        while(in.peek()>=0){
            Position pos=in.position();
            StringBuilder b=new StringBuilder();
            boolean longLine=false;
            Continuation longState=null;
            int part=1;
            while(in.peek()>=0&&in.peek()!='\r'&&in.peek()!='\n'){
                b.append((char)in.read());
                if(b.length()>=CHUNK&&!Character.isHighSurrogate(b.charAt(b.length()-1))&&in.peek()>=0&&in.peek()!='\r'&&in.peek()!='\n'){
                    int cut=b.length();
                    // Carry a potential quote/backslash delimiter into the
                    // next fragment rather than splitting it at the chunk boundary.
                    while(cut>0&&"\\\"'".indexOf(b.charAt(cut-1))>=0)cut--;
                    if(cut>0&&Character.isHighSurrogate(b.charAt(cut-1)))cut--;
                    if(cut==0){
                        if(b.length()<CHUNK*2)continue;
                        cut=b.length();
                    }
                    String chunk=b.substring(0,cut);
                    boolean first=!longLine;
                    if(first&&(format==Format.YAML||format==Format.TOML)&&block==null){
                        String head=chunk.stripLeading();
                        if(head.startsWith("- ")&&format==Format.YAML)head=head.substring(2).stripLeading();
                        int split=separator(head,format==Format.YAML?':':'=');
                        String candidate=split>0?head.substring(split+1).stripLeading():head;
                        if(!candidate.isEmpty()&&"[{\"'".indexOf(candidate.charAt(0))>=0){
                            longState=new Continuation(format);longState.fragment(candidate,false);
                        }
                    }else if(longState!=null)longState.fragment(chunk,false);
                    longLine=true;out.accept(new Fact("/line/"+pos.line(),"Line "+pos.line(),Kind.EXPRESSION,chunk,pos,part++,false));b.delete(0,cut);
                }
            }
            String eol=readEol(in);
            String raw=b.toString(),trim=raw.trim();
            if(longLine){
                String path="/line/"+pos.line(),label="Line "+pos.line();
                if(longState!=null){
                    longState.line(raw);
                    if(longState.open()){
                        one(out,path,"Interpretation",Kind.NOTICE,"Long multiline expression retained as exact source.",pos);
                        out.accept(new Fact(path,label,Kind.EXPRESSION,raw,pos,part++,false));
                        drainLongExpression(in,out,longState,path,label,pos,part,eol);continue;
                    }
                }
                out.accept(new Fact(path,label,Kind.EXPRESSION,raw,pos,part,true));continue;
            }
            int indent=raw.length()-raw.stripLeading().length();
            if(block!=null){
                if(trim.isEmpty()||indent>block.parentIndent()){
                    one(out,child(block.path(),"line@"+pos.line()),"Block line "+pos.line(),Kind.TEXT,raw,pos);continue;
                }
                block=null;
            }
            if(trim.isEmpty()){one(out,"/line/"+pos.line(),"Blank line",Kind.EMPTY,raw,pos);continue;}
            if(format==Format.TEXT){
                one(out,"/line/"+pos.line(),"Line "+pos.line(),Kind.TEXT,raw,pos);continue;
            }
            if(trim.startsWith("#")||format==Format.INI&&trim.startsWith(";")){
                one(out,"/line/"+pos.line(),"Comment",Kind.COMMENT,raw,pos);continue;
            }
            if(format==Format.YAML&&(trim.matches("---(?:\\s+#.*)?")||trim.matches("\\.\\.\\.(?:\\s+#.*)?"))){
                levels.clear();anchors.clear();explicitKeys.clear();one(out,"/line/"+pos.line(),"Document boundary",Kind.EXPRESSION,trim,pos);continue;
            }
            String table=trim;
            if(format==Format.TOML&&trim.startsWith("[")){
                int close=tableEnd(trim);
                if(close>0&&trim.substring(close).stripLeading().startsWith("#"))table=trim.substring(0,close);
            }
            if(format!=Format.YAML&&table.startsWith("[")&&table.endsWith("]")){
                section=child("",table);
                if(format==Format.TOML){
                    boolean array=table.startsWith("[[")&&table.endsWith("]]");
                    List<String> key=semanticTomlKey(table.substring(array?2:1,table.length()-(array?2:1)));
                    if(key!=null){
                        String ancestor="";
                        for(int n=key.size()-1;n>0;n--){
                            String accepted=tableInstances.get(key.subList(0,n));
                            if(accepted!=null){ancestor=accepted;break;}
                        }
                        if(!ancestor.isEmpty())section=child(ancestor,table);
                        if(array){
                            // Only descendants of the newly replaced array member
                            // need rebinding; other table instances stay independent.
                            tableInstances.keySet().removeIf(k->k.size()>=key.size()&&k.subList(0,key.size()).equals(key));
                            tableInstances.put(List.copyOf(key),child(section,"item@"+pos.line()));
                        }
                    }
                }
                if(format==Format.TOML&&table.startsWith("[[")&&table.endsWith("]]")){
                    section=child(section,"item@"+pos.line());
                    one(out,section,table,Kind.ROW,raw,pos);
                }else one(out,section,table,Kind.OBJECT,raw,pos);
                continue;
            }
            String parent=section;
            boolean sequence=false;
            if(format==Format.YAML){
                boolean sequenceIndicator=trim.equals("-")||trim.startsWith("- ");
                // YAML permits a block sequence at the same indentation as
                // its mapping key (and explicit value indicator). Retain
                // that value owner, while always closing the preceding item
                // at the same indentation. A following ordinary sibling
                // closes the value owner as before.
                while(!levels.isEmpty()){
                    Level level=levels.peek();
                    if(indent>level.indent()||indent==level.indent()&&sequenceIndicator&&level.indentlessSequence())break;
                    levels.pop();
                }
                parent=levels.isEmpty()?"":levels.peek().path();
                if(sequenceIndicator){
                    parent=child(parent,"item@"+pos.line());sequence=true;
                    one(out,parent,"Item at line "+pos.line(),Kind.ROW,"",pos);
                    trim=trim.length()>1?trim.substring(1).stripLeading():"";
                    levels.push(new Level(indent,parent,false));
                }
            }
            int trimOffset=raw.indexOf(trim,indent);if(trimOffset<0)trimOffset=indent;
            if(format==Format.YAML){
                // YAML representation graphs permit sequence/mapping keys.
                // Keep an explicit key node and its value together without
                // coercing the key to a string or expanding alias graphs.
                int entryIndent=sequence?indent+2:indent;
                explicitKeys.entrySet().removeIf(x->x.getValue().indent()>entryIndent);
                String slot=parent+"\u0000"+entryIndent;
                boolean keyMark=trim.equals("?")||trim.startsWith("? ");
                boolean valueMark=trim.equals(":")||trim.startsWith(": ");
                if(keyMark){
                    String entry=child(parent,"entry@"+pos.line()),keyPath=child(entry,"key");
                    explicitKeys.put(slot,new ExplicitYamlKey(entryIndent,entry));
                    one(out,entry,"Explicit mapping entry",Kind.OBJECT,"",pos);
                    String key=trim.substring(1).stripLeading();Position keyPos=at(pos,trimOffset+trim.length()-key.length());
                    if(key.isEmpty()){one(out,keyPath,"Explicit key",Kind.EXPRESSION,"",keyPos);levels.push(new Level(entryIndent,keyPath,true));}
                    else if(key.matches("[|>](?:[1-9][+-]?|[+-][1-9]?|)(?:\\s+#.*)?")){
                        one(out,keyPath,"Explicit key",Kind.EXPRESSION,key,keyPos);block=new LiteralBlock(entryIndent,keyPath);
                    }else{configValue(format,in,out,anchors,keyPath,"Explicit key",key,keyPos,eol);
                        if(key.matches("&[^\\s,\\[\\]{}]+(?:\\s+#.*)?"))levels.push(new Level(entryIndent,keyPath,true));}
                    continue;
                }
                ExplicitYamlKey pending=explicitKeys.remove(slot);
                if(valueMark&&pending!=null){
                    String valuePath=child(pending.entry(),"value"),value=trim.substring(1).stripLeading();Position valuePos=at(pos,trimOffset+trim.length()-value.length());
                    if(value.isEmpty()){one(out,valuePath,"Explicit value",Kind.EXPRESSION,"",valuePos);levels.push(new Level(entryIndent,valuePath,true));}
                    else if(value.matches("[|>](?:[1-9][+-]?|[+-][1-9]?|)(?:\\s+#.*)?")){
                        one(out,valuePath,"Explicit value",Kind.EXPRESSION,value,valuePos);block=new LiteralBlock(entryIndent,valuePath);
                    }else{configValue(format,in,out,anchors,valuePath,"Explicit value",value,valuePos,eol);
                        if(value.matches("&[^\\s,\\[\\]{}]+(?:\\s+#.*)?"))levels.push(new Level(entryIndent,valuePath,true));}
                    continue;
                }
            }
            int sep=separator(trim,format==Format.YAML?':':'=');
            if(sep<0&&format==Format.INI)sep=separator(trim,':');
            // Block scalars, advanced YAML tags, flow syntax and unknown
            // config syntax are shown literally, without a false evaluation.
            if(sep>0){
                String label=trim.substring(0,sep).trim(),value=trim.substring(sep+1).stripLeading();
                String path=child(parent,label);
                if(format==Format.TOML){
                    List<String> keys=semanticTomlKey(label)==null?null:dotted(label);
                    if(keys!=null&&keys.size()>1){
                        path=parent;
                        for(String key:keys)path=child(path,key);
                    }
                }
                int valueOffset=trimOffset+sep+1+(trim.substring(sep+1).length()-value.length());
                Position valuePos=at(pos,valueOffset);
                if(format==Format.YAML&&value.isEmpty()){
                    one(out,path,label,Kind.EXPRESSION,"",pos);levels.push(new Level(sequence?indent+2:indent,path,true));
                }else{
                    if(format==Format.YAML&&value.matches("[|>](?:[1-9][+-]?|[+-][1-9]?|)(?:\\s+#.*)?")){
                        one(out,path,label,Kind.EXPRESSION,value,valuePos);block=new LiteralBlock(sequence?indent+2:indent,path);
                    }else if(format==Format.YAML||format==Format.TOML){
                        configValue(format,in,out,anchors,path,label,value,valuePos,eol);
                        if(format==Format.YAML&&value.matches("&[^\\s,\\[\\]{}]+(?:\\s+#.*)?"))levels.push(new Level(sequence?indent+2:indent,path,true));
                    }else one(out,path,label,scalarKind(format,value),value,valuePos);
                }
            }else if(sequence&&!trim.isEmpty()){
                Position valuePos=at(pos,trimOffset);
                configValue(format,in,out,anchors,parent,"Value",trim,valuePos,eol);
            }else if(format==Format.YAML&&!trim.isEmpty()&&"[{\"'&*".indexOf(trim.charAt(0))>=0){
                configValue(format,in,out,anchors,child(parent,"line@"+pos.line()),"Value",trim,at(pos,trimOffset),eol);
            }
            else one(out,child(parent,"line@"+pos.line()),"Line "+pos.line(),Kind.EXPRESSION,raw,pos);
        }
    }
    private static Position at(Position start,int offset){return new Position(start.offset()+offset,start.line(),start.column()+offset);}
    private record Anchor(String path,Position position){}
    private static String readEol(Input in)throws IOException{
        if(in.peek()=='\r'){in.read();if(in.peek()=='\n'){in.read();return "\r\n";}return "\r";}
        if(in.peek()=='\n'){in.read();return "\n";}return "";
    }
    private static int tableEnd(String value){
        char quote=0;boolean escape=false;boolean array=value.startsWith("[[");
        for(int i=array?2:1;i<value.length();i++){
            char c=value.charAt(i);
            if(escape){escape=false;continue;}
            if(quote!=0){if(c=='\\'&&quote=='"')escape=true;else if(c==quote)quote=0;continue;}
            if(c=='"'||c=='\'')quote=c;
            else if(c==']')return array&&i+1<value.length()&&value.charAt(i+1)==']'?i+2:array?-1:i+1;
        }
        return -1;
    }
    /** Split dotted TOML keys without interpreting literal quoted dots. */
    private static List<String> dotted(String key){
        ArrayList<String> result=new ArrayList<>();int start=0;char quote=0;boolean escape=false;
        for(int i=0;i<key.length();i++){
            char c=key.charAt(i);
            if(escape){escape=false;continue;}
            if(quote!=0){if(c=='\\'&&quote=='"')escape=true;else if(c==quote)quote=0;continue;}
            if(c=='"'||c=='\'')quote=c;
            else if(c=='.'){String segment=key.substring(start,i).strip();if(segment.isEmpty())return null;result.add(segment);start=i+1;}
        }
        String finalKey=key.substring(start).strip();if(quote!=0||escape||finalKey.isEmpty())return null;
        result.add(finalKey);return result;
    }
    /** Decode TOML key spelling only, not the presented source. Quoted and
     * bare spellings can identify the same table; literal dots remain inside
     * one segment. Invalid escape sequences cannot bind to a valid table. */
    private static List<String> semanticTomlKey(String key){
        List<String> segments=dotted(key);if(segments==null)return null;
        ArrayList<String> decoded=new ArrayList<>(segments.size());
        for(String segment:segments){
            String value=decodeTomlKeySegment(segment);if(value==null)return null;decoded.add(value);
        }
        return decoded;
    }
    private static String decodeTomlKeySegment(String segment){
        if(segment.matches("[A-Za-z0-9_-]+"))return segment;
        if(segment.length()<2)return null;
        char quote=segment.charAt(0);
        if((quote!='\''&&quote!='"')||segment.charAt(segment.length()-1)!=quote)return null;
        StringBuilder value=new StringBuilder();
        for(int i=1;i<segment.length()-1;i++){
            char c=segment.charAt(i);
            if(c==quote||c<0x20&&c!='\t'||c==0x7f)return null;
            if(c!='\\'||quote=='\''){value.append(c);continue;}
            if(++i>=segment.length()-1)return null;
            switch(segment.charAt(i)){
                case 'b' -> value.append('\b');case 't' -> value.append('\t');case 'n' -> value.append('\n');
                case 'f' -> value.append('\f');case 'r' -> value.append('\r');case '"' -> value.append('"');case '\\' -> value.append('\\');
                case 'u','U' -> {
                    int count=segment.charAt(i)=='u'?4:8;
                    if(i+count>=segment.length()-1)return null;
                    long cp=0;
                    for(int j=0;j<count;j++){char digit=segment.charAt(++i);int hex=Character.digit(digit,16);if(hex<0||digit>127)return null;cp=(cp<<4)|hex;}
                    if(cp>Character.MAX_CODE_POINT||cp>=0xd800&&cp<=0xdfff)return null;
                    value.appendCodePoint((int)cp);
                }
                default -> {return null;}
            }
        }
        return value.toString();
    }
    /** Position within a multiline expression; offsets count original UTF-16. */
    private static Position within(Position start,String text,int end){
        long line=start.line(),column=start.column();boolean cr=false;
        for(int i=0;i<end;i++){
            char c=text.charAt(i);
            if(c=='\r'){line++;column=1;cr=true;}
            else if(c=='\n'){if(!cr)line++;column=1;cr=false;}
            else{column++;cr=false;}
        }
        return new Position(start.offset()+end,line,column);
    }
    /**
     * Lexical continuation state shared by quoted values and nested flow
     * expressions. Comments do not open quotes or collections; TOML triple
     * strings have their own closing delimiter. No alias expansion executes.
     */
    private static final class Continuation {
        final Format format;final Deque<Character> brackets=new ArrayDeque<>();
        char quote;boolean triple,escape,invalid,started,comment;
        Continuation(Format format){this.format=format;}
        void line(String line){fragment(line,true);}
        void fragment(String line,boolean endOfLine){
            for(int i=0;i<line.length();i++){
                char c=line.charAt(i);
                if(comment)break;
                if(escape){escape=false;continue;}
                if(quote!=0){
                    if(c=='\\'&&quote=='"'){escape=true;continue;}
                    if(c!=quote)continue;
                    if(triple){if(i+2<line.length()&&line.charAt(i+1)==c&&line.charAt(i+2)==c){i+=2;quote=0;triple=false;}continue;}
                    if(format==Format.YAML&&c=='\''&&i+1<line.length()&&line.charAt(i+1)==c){i++;continue;}
                    quote=0;continue;
                }
                if(c=='#'&&(i==0||Character.isWhitespace(line.charAt(i-1))||format==Format.TOML)){comment=true;continue;}
                if(c=='"'||c=='\''){
                    if(!started||!brackets.isEmpty()){
                        quote=c;triple=format==Format.TOML&&i+2<line.length()&&line.charAt(i+1)==c&&line.charAt(i+2)==c;
                        if(triple)i+=2;
                    }
                    started=true;continue;
                }
                if(c=='['||c=='{'){if(!started||!brackets.isEmpty())brackets.push(c=='['?']':'}');started=true;continue;}
                if(!brackets.isEmpty()&&(c==']'||c=='}')){
                    if(brackets.pop()!=c)invalid=true;
                }
                if(!Character.isWhitespace(c))started=true;
            }
            if(endOfLine){
                if(format==Format.TOML&&quote!=0&&!triple){invalid=true;}
                escape=false;comment=false;
            }
        }
        boolean open(){return !invalid&&(quote!=0||!brackets.isEmpty());}
    }
    private static void drainLongExpression(Input in,Sink out,Continuation state,String path,String label,Position pos,int piece,String eol)throws IOException{
        StringBuilder chunk=new StringBuilder();
        while(state.open()&&!eol.isEmpty()&&in.peek()>=0){
            StringBuilder line=new StringBuilder();chunk.append(eol);
            while(in.peek()>=0&&in.peek()!='\r'&&in.peek()!='\n'){
                line.append((char)in.read());
                if(line.length()>CHUNK*2){
                    int cut=line.length()-1;
                    while(cut>0&&"\\\"'".indexOf(line.charAt(cut-1))>=0)cut--;
                    if(cut>0&&Character.isHighSurrogate(line.charAt(cut-1)))cut--;
                    if(cut<=0){cut=line.length();state.invalid=true;}
                    String prefix=line.substring(0,cut);state.fragment(prefix,false);
                    chunk.append(prefix);line.delete(0,cut);
                    piece=emitExpressionChunks(out,path,label,chunk,pos,piece,false);chunk.setLength(0);
                }
            }
            state.line(line.toString());chunk.append(line);eol=readEol(in);
            if(chunk.length()>=CHUNK){piece=emitExpressionChunks(out,path,label,chunk,pos,piece,false);chunk.setLength(0);}
        }
        emitExpressionChunks(out,path,label,chunk,pos,piece,true);
    }
    private static void configValue(Format format,Input in,Sink out,Map<String,Anchor> anchors,String path,String label,String initial,Position pos,String eol)throws IOException{
        String value=initial;
        int anchorEnd=0;
        if(format==Format.YAML&&value.startsWith("&")){
            while(anchorEnd<value.length()&&!Character.isWhitespace(value.charAt(anchorEnd))&&",[]{}".indexOf(value.charAt(anchorEnd))<0)anchorEnd++;
            if(anchorEnd>1){
                anchors.put(value.substring(1,anchorEnd),new Anchor(path,pos));
                one(out,path,label,Kind.EXPRESSION,value,pos);
                value=value.substring(anchorEnd).stripLeading();
                if(value.isEmpty()||value.startsWith("#"))return;
                pos=at(pos,initial.length()-value.length());
            }
        }
        Continuation continuation=new Continuation(format);continuation.line(value);
        StringBuilder collected=new StringBuilder(value);
        // Keep the semantic transaction bounded by available working memory.
        // On memory pressure keep streaming exact expression chunks rather than
        // emitting partially interpreted values or losing subsequent source.
        long budget=Math.max(CHUNK*4L,Math.min(4L*1024*1024,Runtime.getRuntime().freeMemory()/16));
        int piece=1;boolean literal=false;
        while(continuation.open()&&!eol.isEmpty()&&in.peek()>=0){
            StringBuilder line=new StringBuilder();collected.append(eol);
            while(in.peek()>=0&&in.peek()!='\r'&&in.peek()!='\n'){
                line.append((char)in.read());
                if(line.length()>budget){
                    if(!literal){literal=true;one(out,path,"Interpretation",Kind.NOTICE,"Expression exceeds available semantic working window; exact source retained.",pos);}
                    // Split only at a character that cannot participate in a
                    // quote, escape, CRLF or surrogate pair across chunks.
                    int cut=line.length()-1;
                    while(cut>0&&"\\\"'".indexOf(line.charAt(cut-1))>=0)cut--;
                    if(cut>0&&Character.isHighSurrogate(line.charAt(cut-1)))cut--;
                    // A long run of quote/backslash characters is itself
                    // malformed or ambiguous here. Preserve it as literal.
                    if(cut<=0){cut=line.length();continuation.invalid=true;}
                    String prefix=line.substring(0,cut);
                    continuation.fragment(prefix,false);
                    collected.append(prefix);line.delete(0,cut);
                    piece=emitExpressionChunks(out,path,label,collected,pos,piece,false);collected.setLength(0);
                }
            }
            continuation.line(line.toString());collected.append(line);
            eol=readEol(in);
            if(collected.length()>budget){
                if(!literal){literal=true;one(out,path,"Interpretation",Kind.NOTICE,"Expression exceeds available semantic working window; exact source retained.",pos);}
                piece=emitExpressionChunks(out,path,label,collected,pos,piece,false);collected.setLength(0);
            }
        }
        value=collected.toString();
        if(literal){emitExpressionChunks(out,path,label,collected,pos,piece,true);return;}
        if(format==Format.YAML&&value.startsWith("*")){
            String id=value.substring(1).split("\\s",2)[0];
            Anchor target=anchors.get(id);
            if(target!=null)one(out,path,"Reference",Kind.NOTICE,"Alias references "+target.path()+" ("+target.position().display()+"); not expanded.",pos);
            else one(out,path,"Reference",Kind.NOTICE,"Unresolved alias; exact expression retained.",pos);
        }
        if(!continuation.invalid&&!continuation.open()&&flow(format,value,path,label,pos,out,anchors))return;
        if(continuation.open()||continuation.invalid||!value.isEmpty()&&"[{".indexOf(value.charAt(0))>=0)one(out,path,"Interpretation",Kind.NOTICE,"Unresolved or incomplete expression; exact source retained.",pos);
        int comment=trailingComment(value,format);
        if(comment>=0&&value.substring(0,comment).stripTrailing().length()>0){
            String scalar=value.substring(0,comment).stripTrailing();
            one(out,path,label,scalarKind(format,scalar),scalar,pos);
            one(out,path,"Comment",Kind.COMMENT,value.substring(comment),within(pos,value,comment));
        }else one(out,path,label,scalarKind(format,value),value,pos);
    }
    private static int trailingComment(String value,Format format){
        // Plain scalar only: quoted/compound forms and custom tags remain literal.
        if(value.isEmpty()||"\"'[{!&*".indexOf(value.charAt(0))>=0)return -1;
        for(int i=1;i<value.length();i++)if(value.charAt(i)=='#'&&(format==Format.TOML||Character.isWhitespace(value.charAt(i-1))))return i;
        return -1;
    }

    private static int emitExpressionChunks(Sink out,String path,String label,StringBuilder value,Position pos,int piece,boolean last)throws IOException{
        if(value.length()==0&&last){out.accept(new Fact(path,label,Kind.EXPRESSION,"",pos,piece++,true));return piece;}
        for(int at=0;at<value.length();){
            int end=Math.min(value.length(),at+CHUNK);
            if(end<value.length()&&Character.isHighSurrogate(value.charAt(end-1)))end++;
            out.accept(new Fact(path,label,Kind.EXPRESSION,value.substring(at,end),pos,piece++,last&&end==value.length()));
            at=end;
        }
        return piece;
    }
    /** Parse a complete in-memory flow transaction. Invalid syntax does not
     * emit partial children; large expressions remain in the exact-source view. */
    private static boolean flow(Format format,String value,String path,String label,Position pos,Sink out,Map<String,Anchor> anchors)throws IOException{
        if(value.isEmpty()||(value.charAt(0)!='['&&value.charAt(0)!='{'))return false;
        ArrayList<Fact> pending=new ArrayList<>();
        Flow parser=new Flow(format,value,pos,pending,anchors);
        try{parser.value(path,label,0);parser.space();if(parser.cursor!=value.length())return false;}
        catch(IllegalArgumentException incomplete){return false;}
        for(Fact fact:pending)out.accept(fact);anchors.putAll(parser.localAnchors);return true;
    }
    /** A TOML inline table is a closed object. Semantic key identity must
     * reject duplicate spellings and scalar/object ancestor conflicts before
     * any inferred children are committed. The streaming exact source remains. */
    private static final class KeyRoster {
        final Map<String,KeyRoster> members=new HashMap<>();boolean assigned;
        void add(List<String> segments){
            KeyRoster current=this;
            for(String segment:segments){
                if(current.assigned)throw new IllegalArgumentException("TOML key ancestor already assigned");
                current=current.members.computeIfAbsent(segment,unused->new KeyRoster());
            }
            if(current.assigned||!current.members.isEmpty())throw new IllegalArgumentException("TOML key already assigned");
            current.assigned=true;
        }
    }
    private static final class Flow{
        final Format format;final String text;final Position start;final List<Fact> out;final Map<String,Anchor> anchors,localAnchors=new LinkedHashMap<>();
        final long workingBudget=Math.max(CHUNK*4L,Runtime.getRuntime().freeMemory()/16);
        long estimatedBytes; int cursor,located;Position source;
        Flow(Format f,String t,Position p,List<Fact> o,Map<String,Anchor> a){format=f;text=t;start=p;source=p;out=o;anchors=a;}
        void space(){
            while(cursor<text.length()){
                if(Character.isWhitespace(text.charAt(cursor))){cursor++;continue;}
                if(text.charAt(cursor)=='#'){
                    while(cursor<text.length()&&text.charAt(cursor)!='\r'&&text.charAt(cursor)!='\n')cursor++;
                    continue;
                }
                break;
            }
        }
        void fact(String path,String label,Kind kind,String lexical,int offset){
            // Event offsets are monotone in valid flow grammar.
            estimatedBytes+=128+2L*(path.length()+label.length()+lexical.length());
            if(estimatedBytes>workingBudget)throw new IllegalArgumentException();
            source=offset<located?within(start,text,offset):within(source,text.substring(located,offset),offset-located);
            located=offset;out.add(new Fact(path,label,kind,lexical,source,1,true));
        }
        void value(String path,String label,int depth){
            // Refuse excessive syntax nesting as a literal, never a partial parse.
            if(depth>128)throw new IllegalArgumentException();
            space();if(cursor>=text.length())throw new IllegalArgumentException();int begin=cursor;
            char open=text.charAt(cursor);
            if(format==Format.YAML&&(open=='&'||open=='*')){
                cursor++;
                int idStart=cursor;
                while(cursor<text.length()&&!Character.isWhitespace(text.charAt(cursor))&&",[]{}".indexOf(text.charAt(cursor))<0)cursor++;
                String id=text.substring(idStart,cursor);if(id.isEmpty())throw new IllegalArgumentException();
                String expression=text.substring(begin,cursor);
                fact(path,label,Kind.EXPRESSION,expression,begin);
                if(open=='&'){
                    localAnchors.put(id,new Anchor(path,source));
                    value(path,label,depth+1);
                }else{
                    Anchor target=localAnchors.containsKey(id)?localAnchors.get(id):anchors.get(id);
                    out.add(new Fact(path,"Reference",Kind.NOTICE,target==null?"Unresolved alias; exact expression retained.":
                        "Alias references "+target.path()+" ("+target.position().display()+"); not expanded.",source,1,true));
                }
                return;
            }
            if(open=='['||open=='{'){
                boolean array=open=='[';char close=array?']':'}';cursor++;
                fact(path,label,array?Kind.ARRAY:Kind.OBJECT,"",begin);space();int index=0;
                KeyRoster roster=!array&&format==Format.TOML?new KeyRoster():null;
                if(cursor<text.length()&&text.charAt(cursor)==close){fact(path,label,Kind.END,"",cursor++);return;}
                while(true){
                    space();if(cursor>=text.length())throw new IllegalArgumentException();
                    String key;int keyStart=cursor;
                    if(array)key=Integer.toString(index++);
                    else{
                        key=token(true).strip();if(key.isEmpty())throw new IllegalArgumentException();
                        space();
                        char delimiter=format==Format.YAML?':':'=';
                        if(cursor>=text.length()||text.charAt(cursor++)!=delimiter)throw new IllegalArgumentException();
                    }
                    String memberPath=child(path,key);
                    if(!array&&format==Format.TOML){
                        List<String> semantic=semanticTomlKey(key);
                        if(semantic==null)throw new IllegalArgumentException();
                        roster.add(semantic);
                        memberPath=path;for(String segment:dotted(key))memberPath=child(memberPath,segment);
                    }
                    if(!array)fact(memberPath,key,Kind.FIELD,key,keyStart);
                    value(memberPath,key,depth+1);space();
                    if(cursor>=text.length())throw new IllegalArgumentException();char next=text.charAt(cursor++);
                    if(next==close){fact(path,label,Kind.END,"",cursor-1);return;}
                    if(next!=',')throw new IllegalArgumentException();space();
                    if(cursor<text.length()&&text.charAt(cursor)==close){
                        if(!array&&format==Format.TOML)throw new IllegalArgumentException();
                        fact(path,label,Kind.END,"",cursor++);return;
                    }
                }
            }
            String lex=token(false).stripTrailing();if(lex.isEmpty())throw new IllegalArgumentException();
            fact(path,label,scalarKind(format,lex),lex,begin);
        }
        String token(boolean key){
            int from=cursor;char quote=0;boolean escape=false,triple=false;
            while(cursor<text.length()){
                char c=text.charAt(cursor);
                if(escape){escape=false;cursor++;continue;}
                if(quote!=0){
                    if(c=='\\'&&quote=='"'){escape=true;cursor++;continue;}
                    if(c==quote){
                        if(triple){
                            if(cursor+2<text.length()&&text.charAt(cursor+1)==c&&text.charAt(cursor+2)==c){cursor+=3;quote=0;triple=false;continue;}
                            cursor++;continue;
                        }
                        if(format==Format.YAML&&quote=='\''&&cursor+1<text.length()&&text.charAt(cursor+1)=='\''){cursor+=2;continue;}
                        quote=0;
                    }
                    cursor++;continue;
                }
                if(c=='"'||c=='\''){
                    quote=c;triple=format==Format.TOML&&cursor+2<text.length()&&text.charAt(cursor+1)==c&&text.charAt(cursor+2)==c;
                    cursor+=triple?3:1;continue;
                }
                if(c==','||c==']'||c=='}'||key&&c==(format==Format.YAML?':':'='))break;
                if(c=='#'&&(cursor==from||Character.isWhitespace(text.charAt(cursor-1))))break;
                if(c=='['||c=='{')throw new IllegalArgumentException();
                cursor++;
            }
            if(quote!=0||escape)throw new IllegalArgumentException();return text.substring(from,cursor);
        }
    }
    private static Kind scalarKind(Format format,String value){
        if(value.isEmpty())return Kind.EMPTY;
        if(format==Format.INI)return Kind.EXPRESSION;
        // Exact lexical types only; compound YAML/TOML expressions stay
        // visible without being evaluated or silently coerced.
        if(format==Format.YAML&&(value.equals("null")||value.equals("Null")||value.equals("NULL")||value.equals("~")))return Kind.NULL;
        if(value.equals("true")||value.equals("false")||format==Format.YAML&&(value.equals("True")||value.equals("False")||value.equals("TRUE")||value.equals("FALSE")))return Kind.BOOLEAN;
        if(NUMBER.matcher(value).matches()||(format==Format.YAML&&DECIMAL.matcher(value).matches()))return Kind.NUMBER;
        if(format==Format.TOML&&(value.matches("[+-]?(?:0|[1-9](?:_?[0-9])*)(?:\\.[0-9](?:_?[0-9])*)?(?:[eE][+-]?[0-9](?:_?[0-9])*)?")
            ||value.matches("0x[0-9A-Fa-f](?:_?[0-9A-Fa-f])*|0o[0-7](?:_?[0-7])*|0b[01](?:_?[01])*")))return Kind.NUMBER;
        return Kind.EXPRESSION;
    }
    private static int separator(String value,char wanted){
        char quote=0;boolean escape=false;int nesting=0;
        for(int i=0;i<value.length();i++){
            char c=value.charAt(i);
            if(escape){escape=false;continue;}
            if(c=='\\'&&quote=='"'){escape=true;continue;}
            if(quote!=0){if(c==quote)quote=0;continue;}
            if(c=='"'||c=='\''){quote=c;continue;}
            if(c=='['||c=='{'||c=='(')nesting++;
            if(c==']'||c=='}'||c==')')nesting--;
            if(c==wanted&&nesting==0&&(wanted!=':'||i+1==value.length()||Character.isWhitespace(value.charAt(i+1))))return i;
        }
        return -1;
    }

    private static void xml(Reader source,Sink out,BooleanSupplier cancelled)throws Exception{
        SAXParserFactory factory=SAXParserFactory.newInstance();
        factory.setNamespaceAware(true);
        XMLReader reader=factory.newSAXParser().getXMLReader();
        // Fail closed on parsers that cannot prohibit external entities.
        reader.setFeature("http://xml.org/sax/features/external-general-entities",false);
        reader.setFeature("http://xml.org/sax/features/external-parameter-entities",false);
        try{reader.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd",false);}catch(SAXException ignored){}
        class Handler extends DefaultHandler2{
            Locator locator;
            final Deque<String> paths=new ArrayDeque<>();
            final Deque<Long> orders=new ArrayDeque<>();
            final List<String[]> namespaces=new ArrayList<>();
            long rootOrder;
            private Position pos(){return new Position(-1,locator==null?-1:locator.getLineNumber(),locator==null?-1:locator.getColumnNumber());}
            private void ensure()throws SAXException{if(cancelled.getAsBoolean()||Thread.currentThread().isInterrupted())throw new SAXException("XML inspection cancelled");}
            private String current(){return paths.isEmpty()?"":paths.peek();}
            private void emit(String path,String label,Kind k,String value)throws SAXException{
                ensure();try{one(out,path,label,k,value,pos());}catch(IOException e){throw new SAXException(e);}
            }
            @Override public void setDocumentLocator(Locator l){locator=l;}
            @Override public void startPrefixMapping(String prefix,String uri){namespaces.add(new String[]{prefix,uri});}
            @Override public void startElement(String uri,String local,String q,Attributes attrs)throws SAXException{
                String label=q.isEmpty()?local:q;
                long order;
                if(orders.isEmpty())order=++rootOrder;else{order=orders.pop()+1;orders.push(order);}
                String path=child(current(),label+"["+order+"]");
                emit(path,label,Kind.OBJECT,"");
                paths.push(path);orders.push(0L);
                for(String[] pair:namespaces)emit(child(path,"@xmlns:"+pair[0]),"xmlns:"+pair[0],Kind.ATTRIBUTE,pair[1]);
                namespaces.clear();
                for(int i=0;i<attrs.getLength();i++){
                    String a=attrs.getQName(i);if(a.isEmpty())a=attrs.getLocalName(i);
                    emit(child(path,"@"+a),a,Kind.ATTRIBUTE,attrs.getValue(i));
                }
            }
            @Override public void endElement(String uri,String local,String q)throws SAXException{
                emit(current(),q.isEmpty()?local:q,Kind.END,"");
                paths.pop();orders.pop();
            }
            @Override public void characters(char[] ch,int start,int length)throws SAXException{
                if(length>0)emit(child(current(),"#text"),"Text",Kind.TEXT,new String(ch,start,length));
            }
            @Override public void processingInstruction(String target,String data)throws SAXException{emit(child(current(),"?"+target),target,Kind.EXPRESSION,data);}
            @Override public void comment(char[] ch,int start,int length)throws SAXException{emit(child(current(),"#comment"),"Comment",Kind.COMMENT,new String(ch,start,length));}
            @Override public void startDTD(String name,String publicId,String systemId)throws SAXException{throw new SAXException("DTD not imported; original remains available");}
            @Override public InputSource resolveEntity(String name,String publicId,String baseURI,String systemId)throws SAXException{throw new SAXException("External entity blocked");}
            @Override public InputSource resolveEntity(String publicId,String systemId)throws SAXException{throw new SAXException("External entity blocked");}
            @Override public void error(SAXParseException e)throws SAXException{throw e;}
            @Override public void fatalError(SAXParseException e)throws SAXException{throw e;}
        }
        Handler h=new Handler();
        reader.setEntityResolver(h);reader.setContentHandler(h);reader.setErrorHandler(h);
        // Lexical handler forbids DTD before internal expansion.
        reader.setProperty("http://xml.org/sax/properties/lexical-handler",h);
        reader.parse(new InputSource(source));
    }

    /** A layout hint is explicitly interpretive. The source order remains
     * available regardless of the choice; nothing is dropped or auto-reordered. */
    enum Layout { DOCUMENT, TABLE, CHRONOLOGICAL, RECORDS, NARRATIVE }
    record Interpretation(Layout layout,String evidence,String headingShape,String proseShape){
        Interpretation(Layout layout,String evidence){this(layout,evidence,"","");}
    }
    private static final Pattern RECORD_COMPONENT=Pattern.compile("/(?:[0-9]+|item@[0-9]+)(?=/|$)");
    static String recordShape(String path){return RECORD_COMPONENT.matcher(path).replaceAll("/*");}
    static boolean dateValue(String value){
        if(value.length()<10||value.charAt(4)!='-'||value.charAt(7)!='-')return false;
        try{java.time.LocalDate.parse(value);return true;}catch(java.time.format.DateTimeParseException absent){}
        String iso=value.replace(' ','T');
        try{java.time.OffsetDateTime.parse(iso);return true;}catch(java.time.format.DateTimeParseException absent){}
        try{java.time.LocalDateTime.parse(iso);return true;}catch(java.time.format.DateTimeParseException absent){return false;}
    }
    /** Incremental structural and content evidence, independent of display
     * page boundaries. No new fields, record roles or time order are written
     * back into the original. Only observed field shapes and bounded value
     * fingerprints are retained; all actual facts are independently stored. */
    static final class LayoutStudy {
        final long budget;long used,repeated,timestamps,leaves;
        private final Map<String,FieldProfile> fields=new LinkedHashMap<>();
        private static final class FieldProfile{
            final String group;String priorRecord="";long count,shortText,prose;final Set<String> distinct=new HashSet<>();boolean exactDistinct=true;
            FieldProfile(String group){this.group=group;}
        }
        LayoutStudy(long budget){this.budget=Math.max(1024,budget);}
        void observe(Fact f){
            if(f.kind==Kind.ROW)repeated++;
            if(f.structural()||f.kind==Kind.FIELD||f.kind==Kind.COMMENT||f.kind==Kind.NOTICE)return;
            leaves++;if(f.part!=1||!f.last)return;
            if(dateValue(f.value))timestamps++;
            String shape=recordShape(f.path),parent=f.path.contains("/")?f.path.substring(0,f.path.lastIndexOf('/')):"";
            if(shape.equals(f.path)||parent.isEmpty())return;
            FieldProfile profile=fields.get(shape);
            if(profile==null){long cost=256L+4L*shape.length();if(cost>budget-used)return;used+=cost;
                fields.put(shape,profile=new FieldProfile(recordShape(parent)));}
            if(profile.priorRecord.equals(parent))return;
            if(profile.count>0)repeated++;profile.priorRecord=parent;profile.count++;
            if(f.kind!=Kind.STRING||f.value.isBlank()||dateValue(f.value))return;
            int chars=f.value.codePointCount(0,f.value.length());
            long letters=f.value.codePoints().filter(Character::isLetter).count();
            boolean languageLike=letters*2L>=chars&&(f.value.codePoints().anyMatch(c->Character.isWhitespace(c)||".,;!?。！？、".indexOf(c)>=0)||
                f.value.codePoints().anyMatch(c->Character.UnicodeScript.of(c)==Character.UnicodeScript.HAN||Character.UnicodeScript.of(c)==Character.UnicodeScript.HIRAGANA||Character.UnicodeScript.of(c)==Character.UnicodeScript.HANGUL));
            if(chars<=32)profile.shortText++;
            if(chars>24&&languageLike)profile.prose++;
            if(profile.exactDistinct&&!profile.distinct.contains(f.value)){
                long cost=64L+2L*f.value.length();
                if(cost>budget-used)profile.exactDistinct=false;else{profile.distinct.add(f.value);used+=cost;}
            }
        }
        Interpretation result(Format format){
            if(format==Format.CSV||format==Format.TSV||format==Format.SQLITE)return new Interpretation(Layout.TABLE,"Source contains tabular rows.");
            // Detect independently repeated labels and prose-bearing fields by
            // their observed role distribution, not field names like speaker,
            // author or message. This is a narrative presentation suggestion,
            // not a claim that the records are a conversation.
            Map<String,List<Map.Entry<String,FieldProfile>>> proseByGroup=new HashMap<>();
            for(var field:fields.entrySet()){
                FieldProfile p=field.getValue();if(p.exactDistinct&&p.count>=4&&p.prose*4L>=p.count*3L)proseByGroup.computeIfAbsent(p.group,unused->new ArrayList<>()).add(field);
            }
            String heading="",prose="";long strongest=0;boolean tied=false;
            for(var label:fields.entrySet()){
                FieldProfile a=label.getValue();if(!a.exactDistinct||a.count<4||a.shortText*4L<a.count*3L||a.distinct.size()<2||a.distinct.size()*2L>a.count)continue;
                for(var body:proseByGroup.getOrDefault(a.group,List.of())){
                    FieldProfile b=body.getValue();if(a==b||b.count*4L<a.count*3L||a.count*4L<b.count*3L||b.distinct.size()<=a.distinct.size())continue;
                    long strength=Math.min(a.shortText,b.prose);
                    if(strength>strongest){strongest=strength;heading=label.getKey();prose=body.getKey();tied=false;}
                    else if(strength==strongest)tied=true;
                }
            }
            if(strongest>0&&!tied)return new Interpretation(Layout.NARRATIVE,"Repeated short labels and prose-bearing fields; exact record order retained.",heading,prose);
            if(timestamps>=2&&repeated>=2)return new Interpretation(Layout.CHRONOLOGICAL,"Repeated structures contain several valid calendar/time values; displayed in source order.");
            if(repeated>=2&&leaves>0)return new Interpretation(Layout.RECORDS,"Repeated record structure found in this source.");
            return new Interpretation(Layout.DOCUMENT,"Hierarchical fields and source order retained.");
        }
    }
    static Interpretation interpret(List<Fact> window,Format format){
        LayoutStudy study=new LayoutStudy(Math.max(4096L,Runtime.getRuntime().freeMemory()/64));
        for(Fact f:window)study.observe(f);return study.result(format);
    }
}
