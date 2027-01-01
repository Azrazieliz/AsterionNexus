package com.asterion.nexus;

import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Stream a saved multipart/related document to private per-session parts.
 * No WebView file URL, live MIME location lookup or unpacking into the
 * source directory. Headers and boundary syntax are bounded, bodies are not. */
final class NexusOfflineHtmlMimeArchive {
    interface Sink { File store(InputStream bytes)throws IOException; }
    record Part(File file,String mime,String charset,URI location,String contentId){}
    private final Map<String,Part> locations=new HashMap<>();
    private final Map<String,Part> ids=new HashMap<>();
    private final Set<String> origins=new HashSet<>();
    private Part entry;
    private URI base;
    private String entryPath;
    private NexusOfflineHtmlMimeArchive(){}
    Part entry(){return entry;}
    Set<String> origins(){return Collections.unmodifiableSet(origins);}
    String entryPath(){return entryPath;}
    String entryUrl(String host)throws IOException{
        String url=NexusOfflineHtmlPolicy.localUrl(host,entryPath);
        return base.getRawQuery()==null?url:url+"?"+base.getRawQuery();
    }
    Part resolve(URI requested,String host)throws IOException{
        if("cid".equalsIgnoreCase(requested.getScheme())){
            String id=requested.getSchemeSpecificPart();
            return ids.get(stripId(id));
        }
        if(NexusOfflineHtmlPolicy.own(requested,host)){
            String path=NexusOfflineHtmlPolicy.relative(requested,host);
            if(path.equals(entryPath)&&Objects.equals(requested.getRawQuery(),base.getRawQuery()))return entry;
            // Relative CSS/script/media requests share the archive's original
            // origin, but the browser's main origin is never that live site.
            String raw=(base.getScheme()+"://"+base.getRawAuthority()+requested.getRawPath());
            if(requested.getRawQuery()!=null)raw+="?"+requested.getRawQuery();
            return locations.get(NexusOfflineHtmlPolicy.archiveKey(NexusOfflineHtmlPolicy.uri(raw)));
        }
        return locations.get(NexusOfflineHtmlPolicy.archiveKey(requested));
    }
    String localNavigation(URI requested,String host)throws IOException{
        Part part=resolve(requested,host);
        if(part==null||!NexusOfflineHtmlPolicy.html(part.mime()))return null;
        if(part==entry)return entryUrl(host)+(requested.getRawFragment()==null?"":"#"+requested.getRawFragment());
        // Other saved HTML pages on the original origin have stable virtual
        // paths and anchors. Cross-origin saved subdocuments remain resources;
        // never navigate a WebView to a real external origin.
        URI location=part.location();
        if(location==null||!NexusOfflineHtmlPolicy.archivedOrigin(location).equals(NexusOfflineHtmlPolicy.archivedOrigin(base)))return null;
        String suffix=location.getRawPath();
        if(suffix==null||suffix.isEmpty()||"/".equals(suffix))return null;
        String url="https://"+host+suffix+(location.getRawQuery()==null?"":"?"+location.getRawQuery());
        NexusOfflineHtmlPolicy.relative(NexusOfflineHtmlPolicy.uri(url),host);
        return requested.getRawFragment()==null?url:url+"#"+requested.getRawFragment();
    }
    static NexusOfflineHtmlMimeArchive parse(InputStream source,Sink sink)throws IOException{
        PushbackInputStream input=new PushbackInputStream(new BufferedInputStream(source,64*1024),512);
        Map<String,String> outer=headers(input);
        String contentType=outer.get("content-type");
        if(contentType==null||!"multipart/related".equals(NexusOfflineHtmlPolicy.type(contentType)))
            throw new IOException("Saved webpage is not a multipart/related MHTML document");
        NexusOfflineHtmlMimeArchive result=new NexusOfflineHtmlMimeArchive();
        URI preliminary=location(outer.get("content-location"),null);
        if(preliminary==null)preliminary=NexusOfflineHtmlPolicy.uri("https://saved.invalid/index.html");
        Group group=group(input,outer,sink,0);
        List<Part> parts=group.parts();
        result.entry=group.root();
        if(result.entry==null||!NexusOfflineHtmlPolicy.html(result.entry.mime()))throw new IOException("Saved webpage has no HTML root");
        result.base=location(result.entry.location()==null?null:result.entry.location().toString(),preliminary);
        if(result.base==null)result.base=preliminary;
        // A saved file:/// URL is metadata, never a path on this device.
        // Rebase nonweb roots onto a non-routable synthetic archive origin.
        if(!web(result.base))result.base=remapFile(result.base);
        String rootPath=result.base.getRawPath();
        if(rootPath==null||rootPath.isEmpty()||rootPath.endsWith("/"))rootPath=(rootPath==null?"":rootPath)+"index.html";
        if(!rootPath.startsWith("/"))rootPath="/"+rootPath;
        // Keep escaped path components exactly; validate through the same
        // virtual resource fence that WebView requests will use.
        result.entryPath=NexusOfflineHtmlPolicy.relative(NexusOfflineHtmlPolicy.uri("https://archive.invalid"+rootPath),"archive.invalid");
        for(Part raw:parts){
            URI addr=raw.location()==null?null:location(raw.location().toString(),result.base);
            if(addr!=null&&!web(addr))addr=remapFile(addr);
            Part part=new Part(raw.file(),raw.mime(),raw.charset(),addr,raw.contentId());
            if(raw==result.entry)result.entry=part;
            if(!NexusOfflineHtmlPolicy.safeMime(part.mime()))continue; // retained bytes; not an executable web resource.
            if(addr!=null){
                String key=NexusOfflineHtmlPolicy.archiveKey(addr);
                if(result.locations.putIfAbsent(key,part)!=null)throw new IOException("Ambiguous saved resource address");
                result.origins.add(NexusOfflineHtmlPolicy.archivedOrigin(addr));
            }
            if(part.contentId()!=null&&result.ids.putIfAbsent(part.contentId(),part)!=null)throw new IOException("Ambiguous saved content ID");
        }
        return result;
    }
    /** A nested entity has its own boundary and root. Alternatives are mutually
     * exclusive representations of the same content, not conflicting resource
     * addresses. Retain the last usable HTML alternative without admitting
     * resources belonging only to an unselected representation. */
    private record Entity(String id,Part root,List<Part> parts){}
    private record Group(Part root,List<Part> parts){}
    private static Group group(PushbackInputStream input,Map<String,String> envelope,Sink sink,int depth)throws IOException{
        // Bound stack use for adversarial MIME nesting, not the number or size of resources.
        if(depth>128)throw new IOException("Saved webpage nesting exceeds parser stack budget");
        String contentType=envelope.get("content-type"), kind=NexusOfflineHtmlPolicy.type(contentType);
        if(kind==null||!Set.of("multipart/related","multipart/alternative","multipart/mixed").contains(kind))
            throw new IOException("Unsupported nested saved webpage MIME type "+kind);
        String boundary=parameter(contentType,"boundary");
        if(boundary==null||boundary.isEmpty()||boundary.length()>200||!boundary.chars().allMatch(c->c>=32&&c<=126))
            throw new IOException("Invalid MHTML boundary");
        byte[] delimiter=("--"+boundary).getBytes(StandardCharsets.US_ASCII);
        seekFirst(input,delimiter);
        ArrayList<Entity> children=new ArrayList<>();
        boolean terminal=false;
        while(!terminal){
            check();Map<String,String> fields=headers(input);
            String content=fields.get("content-type"),mime=NexusOfflineHtmlPolicy.type(content);
            if(mime==null)mime="text/plain";
            URI address=location(fields.get("content-location"),null);
            String id=stripId(fields.get("content-id"));
            BoundaryBody body=new BoundaryBody(input,delimiter);
            Entity entity;
            try(InputStream decoded=decode(body,fields.get("content-transfer-encoding"))){
                if(mime.startsWith("multipart/")){
                    PushbackInputStream nested=new PushbackInputStream(new BufferedInputStream(decoded,8192),512);
                    Group nestedGroup=group(nested,fields,sink,depth+1);
                    // Consume the nested epilogue and any remaining transfer bytes.
                    byte[] discard=new byte[8192];while(nested.read(discard)!=-1)check();
                    Part nestedRoot=nestedGroup.root();
                    ArrayList<Part> nestedParts=new ArrayList<>(nestedGroup.parts());
                    if(nestedRoot!=null&&id!=null&&!id.equals(nestedRoot.contentId())){
                        // The container's CID denotes its selected representation,
                        // not an independently executable or filesystem resource.
                        nestedParts.add(new Part(nestedRoot.file(),nestedRoot.mime(),nestedRoot.charset(),null,id));
                    }
                    entity=new Entity(id,nestedRoot,nestedParts);
                }else{
                    File staged=sink.store(decoded);
                    Part part=new Part(staged,mime,parameter(content,"charset"),address,id);
                    entity=new Entity(id,part,List.of(part));
                }
                // Base64 decoders may stop immediately after padded data. Finish
                // the underlying boundary stream before reading another header.
                for(int tail;(tail=body.read())!=-1;){check();
                    if("base64".equalsIgnoreCase(fields.get("content-transfer-encoding"))&&tail!=' '&&tail!='\t'&&tail!='\r'&&tail!='\n')
                        throw new IOException("Unexpected bytes after encoded MHTML part");
                }
            }
            if(body.state==0)throw new EOFException("MHTML part ended without a boundary");
            terminal=body.state==2;children.add(entity);
        }
        Entity chosen=null;
        String rootId=stripId(parameter(contentType,"start"));
        if(rootId!=null){
            for(Entity child:children)if(rootId.equals(child.id())||child.root()!=null&&rootId.equals(child.root().contentId())){
                if(chosen!=null)throw new IOException("Ambiguous MHTML root");chosen=child;
            }
            if(chosen==null)throw new IOException("Missing declared MHTML root");
        }else if("multipart/alternative".equals(kind)){
            for(Entity child:children)if(child.root()!=null&&NexusOfflineHtmlPolicy.html(child.root().mime()))chosen=child;
            if(chosen==null&&!children.isEmpty())chosen=children.get(children.size()-1);
        }else{
            for(Entity child:children)if(child.root()!=null&&NexusOfflineHtmlPolicy.html(child.root().mime())){chosen=child;break;}
            if(chosen==null&&!children.isEmpty())chosen=children.get(0);
        }
        if(chosen==null||chosen.root()==null)throw new IOException("Saved webpage MIME group has no root representation");
        Part root=chosen.root();ArrayList<Part> flattened=new ArrayList<>();
        for(Entity child:children)if(!"multipart/alternative".equals(kind)||child==chosen)flattened.addAll(child.parts());
        if(depth>0){
            URI container=location(envelope.get("content-location"),null);
            URI rootAddress=root.location()==null?container:container==null?root.location():container.resolve(root.location());
            // Resolve relative child addresses within an absolute nested root. A
            // relative top-level envelope must remain relative until its actual
            // containing root is established by the enclosing archive.
            if(rootAddress!=null&&(rootAddress.isAbsolute()||root.location()==null)){
                ArrayList<Part> resolved=new ArrayList<>(flattened.size());
                for(Part raw:flattened){
                    URI addr=raw==root?rootAddress:raw.location()==null?null:rootAddress.isAbsolute()?rootAddress.resolve(raw.location()):raw.location();
                    Part bound=new Part(raw.file(),raw.mime(),raw.charset(),addr,raw.contentId());
                    if(raw==root)root=bound;resolved.add(bound);
                }
                flattened=resolved;
            }
        }
        return new Group(root,flattened);
    }
    private static boolean web(URI uri){return uri.getHost()!=null&&("http".equals(uri.getScheme())||"https".equals(uri.getScheme()));}
    private static URI remapFile(URI uri)throws IOException{
        if(!"file".equals(uri.getScheme())||uri.getRawPath()==null)throw new IOException("Unsupported saved webpage location");
        return NexusOfflineHtmlPolicy.uri("https://saved.invalid"+uri.getRawPath()+
            (uri.getRawQuery()==null?"":"?"+uri.getRawQuery()));
    }
    private static URI location(String value,URI base)throws IOException{
        if(value==null||value.isBlank())return null;
        URI uri=NexusOfflineHtmlPolicy.uri(value.trim());
        return base==null?uri:base.resolve(uri);
    }
    private static String stripId(String id){
        if(id==null)return null;String x=id.trim();
        if(x.startsWith("<")&&x.endsWith(">"))x=x.substring(1,x.length()-1);
        return x.isEmpty()?null:x;
    }
    static String parameter(String header,String wanted){
        if(header==null)return null;
        int i=header.indexOf(';');
        while(i>=0&&i<header.length()){
            i++;while(i<header.length()&&Character.isWhitespace(header.charAt(i)))i++;
            int start=i;
            while(i<header.length()&&header.charAt(i)!='='&&header.charAt(i)!=';')i++;
            String name=header.substring(start,i).trim();
            if(i>=header.length())return null;
            if(header.charAt(i)==';')continue;
            i++;while(i<header.length()&&Character.isWhitespace(header.charAt(i)))i++;
            StringBuilder value=new StringBuilder();
            if(i<header.length()&&header.charAt(i)=='"'){
                i++;while(i<header.length()){
                    char c=header.charAt(i++);
                    if(c=='"')break;
                    if(c=='\\'&&i<header.length())c=header.charAt(i++);
                    value.append(c);
                }
                while(i<header.length()&&header.charAt(i)!=';')i++;
            }else{
                while(i<header.length()&&header.charAt(i)!=';')value.append(header.charAt(i++));
            }
            if(name.equalsIgnoreCase(wanted))return value.toString().trim();
        }
        return null;
    }
    private static void check()throws InterruptedIOException{if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Saved webpage opening cancelled");}
    private static Map<String,String> headers(InputStream in)throws IOException{
        LinkedHashMap<String,String> fields=new LinkedHashMap<>();String key=null;int total=0;
        while(true){
            check();String line=line(in);
            if(line==null)throw new EOFException("Incomplete MHTML header");
            total=Math.addExact(total,line.length()+2);
            if(total>256*1024)throw new IOException("MHTML header syntax exceeds resource budget");
            if(line.isEmpty())return fields;
            if(line.charAt(0)==' '||line.charAt(0)=='\t'){
                if(key==null)throw new IOException("Unbound MHTML header continuation");
                fields.put(key,fields.get(key)+" "+line.strip());continue;
            }
            int colon=line.indexOf(':');if(colon<=0)throw new IOException("Invalid MHTML header");
            key=line.substring(0,colon).trim().toLowerCase(Locale.ROOT);
            if(!key.matches("[a-z0-9-]+")||fields.putIfAbsent(key,line.substring(colon+1).strip())!=null)
                throw new IOException("Duplicate or invalid MHTML header");
        }
    }
    private static String line(InputStream in)throws IOException{
        ByteArrayOutputStream text=new ByteArrayOutputStream();int c;
        while((c=in.read())!=-1&&c!='\n'){
            if(text.size()>=256*1024)throw new IOException("MHTML header line exceeds syntax budget");
            text.write(c);
        }
        if(c==-1&&text.size()==0)return null;
        String value=text.toString(StandardCharsets.ISO_8859_1.name());
        return value.endsWith("\r")?value.substring(0,value.length()-1):value;
    }
    private static void seekFirst(PushbackInputStream input,byte[] delimiter)throws IOException{
        boolean start=true;int c;
        while((c=input.read())!=-1){
            check();
            if(start&&c==delimiter[0]){
                input.unread(c);int state=match(input,delimiter);
                if(state==1)return;if(state==2)throw new IOException("Empty MHTML archive");
                c=input.read();if(c==-1)break;
            }
            start=c=='\n';
        }
        throw new EOFException("Missing first MHTML boundary");
    }
    /** A boundary is a complete line, not a byte substring in a resource.
     * Failed lookahead is pushed back unchanged. */
    private static int match(PushbackInputStream in,byte[] delimiter)throws IOException{
        byte[] look=new byte[delimiter.length+256];int n=0,c;
        while(n<delimiter.length){
            c=in.read();if(c<0)break;look[n]=(byte)c;
            if(look[n]!=delimiter[n]){n++;in.unread(look,0,n);return 0;}n++;
        }
        if(n!=delimiter.length){in.unread(look,0,n);return 0;}
        c=in.read();if(c>=0)look[n++]=(byte)c;
        int state=1;
        if(c=='-'){
            c=in.read();if(c>=0)look[n++]=(byte)c;
            if(c!='-'){in.unread(look,0,n);return 0;}
            state=2;c=in.read();if(c>=0)look[n++]=(byte)c;
        }
        while((c==' '||c=='\t')&&n<look.length){c=in.read();if(c>=0)look[n++]=(byte)c;}
        if(c=='\r'&&n<look.length){c=in.read();if(c>=0)look[n++]=(byte)c;}
        if(c=='\n'||c==-1&&state==2)return state;
        in.unread(look,0,n);return 0;
    }
    private static final class BoundaryBody extends InputStream{
        final PushbackInputStream in;final byte[] delimiter;int state,pending=-1;boolean initial=true;
        BoundaryBody(PushbackInputStream in,byte[] delimiter){this.in=in;this.delimiter=delimiter;}
        @Override public int read()throws IOException{
            if(state!=0)return -1;
            if(pending>=0){int c=pending;pending=-1;return c;}
            if(initial){initial=false;int found=match(in,delimiter);if(found!=0){state=found;return -1;}}
            int c=in.read();if(c==-1)throw new EOFException("Incomplete MHTML body");
            if(c=='\r'){
                int next=in.read();if(next!='\n'){if(next!=-1)in.unread(next);return c;}
                int found=match(in,delimiter);if(found!=0){state=found;return -1;}
                pending='\n';return c;
            }
            if(c=='\n'){int found=match(in,delimiter);if(found!=0){state=found;return -1;}}
            return c;
        }
        @Override public int read(byte[] b,int off,int len)throws IOException{
            Objects.checkFromIndexSize(off,len,b.length);if(len==0)return 0;int total=0;
            while(total<len){int c=read();if(c<0)break;b[off+total++]=(byte)c;}
            return total==0?-1:total;
        }
        @Override public void close(){} // enclosing source owns the input
    }
    private static InputStream decode(InputStream in,String encoding)throws IOException{
        if(encoding==null||Set.of("7bit","8bit","binary").contains(encoding.toLowerCase(Locale.ROOT)))return in;
        return switch(encoding.toLowerCase(Locale.ROOT)){
            case "base64"->Base64.getDecoder().wrap(new FilterInputStream(in){
                @Override public int read()throws IOException{int c;do{c=super.read();}while(c==' '||c=='\t'||c=='\r'||c=='\n');return c;}
                @Override public int read(byte[] b,int o,int l)throws IOException{
                    if(l==0)return 0;int n=0;while(n<l){int c=read();if(c<0)break;b[o+n++]=(byte)c;}return n==0?-1:n;
                }
            });
            case "quoted-printable"->new FilterInputStream(in){
                @Override public int read()throws IOException{
                    int c;
                    while((c=super.read())=='='){
                        int a=super.read();
                        if(a=='\n')continue;
                        if(a=='\r'){if(super.read()!='\n')throw new IOException("Malformed quoted-printable newline");continue;}
                        int b=super.read(),x=Character.digit(a,16),y=Character.digit(b,16);
                        if(x<0||y<0)throw new IOException("Invalid quoted-printable resource");
                        return (x<<4)|y;
                    }
                    return c;
                }
                @Override public int read(byte[] b,int o,int l)throws IOException{
                    if(l==0)return 0;int n=0;while(n<l){int c=read();if(c<0)break;b[o+n++]=(byte)c;}return n==0?-1:n;
                }
            };
            default->throw new IOException("Unsupported MHTML transfer encoding "+encoding);
        };
    }
}
