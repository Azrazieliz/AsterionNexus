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
    private final Map<File,Part> locatedFiles=new HashMap<>();
    private final Map<File,String> anonymousPaths=new HashMap<>();
    private final Map<String,Part> anonymousParts=new HashMap<>();
    private final Set<String> origins=new HashSet<>();
    private final TreeMap<String,String> groupTokens=new TreeMap<>();
    private final Map<String,String> tokenGroups=new HashMap<>();
    private Part entry;
    private URI base;
    private String rootGroup,entryPath;
    private int aliasBudget=256;
    private NexusOfflineHtmlMimeArchive(){}
    Part entry(){return entry;}
    /** Original web origins are metadata, not browsing authorization. Any
     * request under these origins must still resolve to an exact admitted
     * part. File origins are deliberately absent from the returned set. */
    Set<String> origins(){return Collections.unmodifiableSet(origins);}
    Set<String> renderingOrigins(String host){
        Set<String> admitted=new HashSet<>(origins);admitted.addAll(virtualOrigins(host));return admitted;
    }
    Set<String> virtualOrigins(String host){
        Set<String> admitted=new HashSet<>();admitted.add("https://"+host);
        for(String token:tokenGroups.keySet())admitted.add("https://"+virtualHost(host,token));
        if(!anonymousParts.isEmpty())admitted.add("https://"+virtualHost(host,"cid"));
        return admitted;
    }
    boolean owns(URI requested,String host){return token(requested,host)!=null;}
    String entryPath(){return entryPath;}
    int aliasBudget(){return aliasBudget;}
    String entryUrl(String host)throws IOException{return virtualUrl(entry,host,null);}
    private static String virtualHost(String host,String token){return token.isEmpty()?host:token+"."+host;}
    private String token(URI url,String host){
        if(NexusOfflineHtmlPolicy.own(url,host))return "";
        String candidate=url.getHost(),suffix="."+host;
        if(candidate==null||!candidate.endsWith(suffix)||!NexusOfflineHtmlPolicy.own(url,candidate))return null;
        String group=candidate.substring(0,candidate.length()-suffix.length());
        return tokenGroups.containsKey(group)||("cid".equals(group)&&!anonymousParts.isEmpty())?group:null;
    }
    /** The address fence operates on URI metadata only. In particular it
     * does not call File(URI), ContentResolver, a cloud client, or a provider.
     * file:///C:/..., file:///..., and UNC authorities retain distinct
     * archived paths instead of being recast as paths on the phone. */
    private record Address(String origin,String path,String query){
        String key(){return origin+path+(query==null?"":"?"+query);}
    }
    private static Address address(URI input)throws IOException{
        URI url=NexusOfflineHtmlPolicy.uri(input.normalize().toASCIIString());
        String scheme=url.getScheme()==null?"":url.getScheme().toLowerCase(Locale.ROOT);
        String path=url.getRawPath();
        if(path==null||path.isEmpty())path="/";
        if(!path.startsWith("/")||url.getRawUserInfo()!=null||url.isOpaque())throw new IOException("Invalid archived resource address");
        for(String segment:path.split("/",-1))if(segment.matches("(?i)(?:\\.|%2e){1,2}"))
            throw new IOException("Ambiguous archived path segment");
        if("file".equals(scheme)){
            String authority=url.getRawAuthority();
            if(authority!=null&&!authority.isEmpty()&&(url.getHost()==null||url.getPort()!=-1))
                throw new IOException("Invalid archived file authority");
            return new Address("file://"+(authority==null?"":authority.toLowerCase(Locale.ROOT)),path,url.getRawQuery());
        }
        if(!"http".equals(scheme)&&!"https".equals(scheme)||url.getHost()==null)
            throw new IOException("Unsupported saved resource address");
        String origin=scheme+"://"+url.getHost().toLowerCase(Locale.ROOT)+(url.getPort()==-1?"":":"+url.getPort());
        return new Address(origin,path,url.getRawQuery());
    }
    private static boolean web(URI uri){String scheme=uri.getScheme();return uri.getHost()!=null&&("http".equalsIgnoreCase(scheme)||"https".equalsIgnoreCase(scheme));}
    private URI contentBase(Part part){
        if(part.location()!=null)return part.location();
        Part primary=locatedFiles.get(part.file());
        return primary==null?base:primary.location();
    }
    private String virtualUrl(Part part,String host,String fragment)throws IOException{
        Part primary=part.location()==null?locatedFiles.get(part.file()):part;
        String suffix=fragment==null?"":"#"+fragment;
        if(primary==null){
            String path=anonymousPaths.get(part.file());
            if(path==null)throw new IOException("Saved resource has no admitted alias");
            return "https://"+virtualHost(host,"cid")+path+suffix;
        }
        return virtualAddress(address(primary.location()),host)+suffix;
    }
    private String virtualAddress(Address address,String host)throws IOException{
        String token=groupTokens.get(address.origin());
        if(token==null)throw new IOException("Outside the selected MIME archive");
        return "https://"+virtualHost(host,token)+address.path()+
            (address.query()==null?"":"?"+address.query());
    }
    Part resolve(URI requested,String host)throws IOException{
        if("cid".equalsIgnoreCase(requested.getScheme())){
            String id=requested.getSchemeSpecificPart();
            return ids.get(stripId(id));
        }
        String group=token(requested,host);
        if(group!=null){
            String path=requested.getRawPath();
            if(path==null||path.isEmpty())path="/";
            if("cid".equals(group))return requested.getRawQuery()==null?anonymousParts.get(path):null;
            String original=tokenGroups.get(group);
            if(original==null)return null;
            return locations.get(address(NexusOfflineHtmlPolicy.uri(original+path+
                (requested.getRawQuery()==null?"":"?"+requested.getRawQuery()))).key());
        }
        // Never allow a raw file URI to become a WebView resource or
        // navigation. Only a native archival projection may turn an exact
        // admitted file alias into a non-routable synthetic HTTPS address.
        if(!web(requested))return null;
        return locations.get(address(requested).key());
    }
    String localNavigation(URI requested,String host)throws IOException{
        Part part=resolve(requested,host);
        if(part==null||!NexusOfflineHtmlPolicy.html(part.mime()))return null;
        return virtualUrl(part,host,requested.getRawFragment());
    }
    String savedLocation(URI requested,String host){
        String token=token(requested,host);if(token==null)return null;
        return (token.isEmpty()?"":"@"+token+":")+(requested.getRawPath()==null||requested.getRawPath().isEmpty()?"/":requested.getRawPath())+
            (requested.getRawQuery()==null?"":"?"+requested.getRawQuery())+
            (requested.getRawFragment()==null?"":"#"+requested.getRawFragment());
    }
    URI restoredLocation(String saved,String host)throws IOException{
        String token="",suffix=saved;
        if(saved.startsWith("@")){
            int colon=saved.indexOf(':');if(colon<2)throw new IOException("Unknown saved archive location");
            token=saved.substring(1,colon);suffix=saved.substring(colon+1);
            if(!tokenGroups.containsKey(token)&&!("cid".equals(token)&&!anonymousParts.isEmpty()))throw new IOException("Unknown saved archive origin");
        }
        if(!suffix.startsWith("/")||suffix.startsWith("//"))throw new IOException("Invalid saved archive location");
        URI url=NexusOfflineHtmlPolicy.uri("https://"+virtualHost(host,token)+suffix);
        if(!owns(url,host)||localNavigation(url,host)==null)throw new IOException("Saved archive page unavailable");
        return url;
    }
    /** Rebase authored URL syntax without touching displayed text or script
     * source. Relative paths keep their normal semantics in each virtual
     * origin. Unknown addresses are not granted an alias; raw file URLs
     * and live outside resources remain blocked at the browser fence. */
    String rewriteReference(Part owner,String input,String host,boolean baseAttribute){
        if(input==null)return null;
        String text=input.strip().replace("\t","").replace("\r","").replace("\n","");
        if(text.isEmpty()||text.startsWith("#"))return null;
        try{
            URI reference=NexusOfflineHtmlPolicy.uri(text.replace(" ","%20"));
            URI against=contentBase(owner);
            boolean anonymous=owner.location()==null&&!locatedFiles.containsKey(owner.file());
            boolean absolute=reference.isAbsolute()||reference.getRawAuthority()!=null;
            if(!absolute&&!anonymous&&!baseAttribute)return null;
            URI target=against.resolve(reference);
            if("cid".equalsIgnoreCase(target.getScheme())){
                Part cid=ids.get(stripId(target.getSchemeSpecificPart()));
                return cid==null?null:virtualUrl(cid,host,target.getRawFragment());
            }
            Address selected=address(target);
            Part resource=locations.get(selected.key());
            if(resource!=null)return virtualUrl(resource,host,target.getRawFragment());
            // A base URI is a directory/address context, not a byte grant.
            // Rebase it to an already admitted virtual origin only; future
            // resource requests still require a matching exact MIME part.
            if(baseAttribute&&groupTokens.containsKey(selected.origin()))
                return virtualAddress(selected,host)+(target.getRawFragment()==null?"":"#"+target.getRawFragment());
            return null;
        }catch(IOException|IllegalArgumentException invalid){return null;}
    }
    /** Only archived file/cid addresses with already admitted exact bytes.
     * Dynamic fetch/XHR may translate these strings into synthetic HTTPS;
     * the unchanged native resolver still independently checks the part. */
    Map<String,String> dynamicAliases(String host){
        Map<String,String> result=new TreeMap<>();
        for(var item:locations.entrySet())if(item.getKey().startsWith("file://"))try{
            result.put(item.getKey(),virtualUrl(item.getValue(),host,null));
        }catch(IOException unavailable){/* exact part unavailable */}
        for(var item:ids.entrySet())try{result.put("cid:"+item.getKey(),virtualUrl(item.getValue(),host,null));}
        catch(IOException unavailable){/* exact part unavailable */}
        return result;
    }
    static NexusOfflineHtmlMimeArchive parse(InputStream source,Sink sink)throws IOException{
        PushbackInputStream input=new PushbackInputStream(new BufferedInputStream(source,64*1024),512);
        Map<String,String> outer=headers(input);
        String contentType=outer.get("content-type");
        if(contentType==null||!"multipart/related".equals(NexusOfflineHtmlPolicy.type(contentType)))
            throw new IOException("Saved webpage is not a multipart/related MHTML document");
        NexusOfflineHtmlMimeArchive result=new NexusOfflineHtmlMimeArchive();
        URI fallback=NexusOfflineHtmlPolicy.uri("https://saved.invalid/index.html");
        URI preliminary=location(outer.get("content-location"),fallback);
        if(preliminary==null)preliminary=fallback;
        Group group=group(input,outer,sink,0);
        result.base=group.rootAddress(preliminary);
        if(result.base==null)result.base=preliminary;
        // Bind the hierarchy after all roots are known. Relative resources
        // inside a nested related representation are relative to its own
        // root, not to the enclosing page's URL.
        BoundGroup bound=group.bind(result.base,preliminary);
        List<Part> parts=bound.parts();
        result.entry=bound.root();
        if(result.entry==null||!NexusOfflineHtmlPolicy.html(result.entry.mime()))throw new IOException("Saved webpage has no HTML root");
        Address root=address(result.base);result.rootGroup=root.origin();
        result.entryPath=root.path();
        ArrayList<Part> admitted=new ArrayList<>();
        TreeSet<String> groups=new TreeSet<>();groups.add(result.rootGroup);
        for(Part raw:parts){
            URI addr=raw.location();
            Part part=new Part(raw.file(),raw.mime(),raw.charset(),addr,raw.contentId());
            if(raw==result.entry)result.entry=part;
            if(!NexusOfflineHtmlPolicy.safeMime(part.mime()))continue; // staged bytes are not a web resource grant.
            if(addr!=null){
                Address admittedAddress=address(addr);
                if(result.locations.putIfAbsent(admittedAddress.key(),part)!=null)throw new IOException("Ambiguous saved resource address");
                groups.add(admittedAddress.origin());
                result.locatedFiles.putIfAbsent(raw.file(),part);
                if(web(addr))result.origins.add(admittedAddress.origin());
                result.aliasBudget=Math.max(result.aliasBudget,admittedAddress.key().length());
            }
            if(part.contentId()!=null){
                if(result.ids.putIfAbsent(part.contentId(),part)!=null)throw new IOException("Ambiguous saved content ID");
                result.aliasBudget=Math.max(result.aliasBudget,part.contentId().length()+4);
            }
            admitted.add(part);
        }
        int nextGroup=0;
        for(String origin:groups){
            String token=origin.equals(result.rootGroup)?"":"g"+(++nextGroup);
            result.groupTokens.put(origin,token);result.tokenGroups.put(token,origin);
        }
        int anonymous=0;
        for(Part part:admitted)if(part.location()==null&&!result.locatedFiles.containsKey(part.file())
                &&!result.anonymousPaths.containsKey(part.file())&&part.contentId()!=null){
            String path="/part-"+(++anonymous);result.anonymousPaths.put(part.file(),path);result.anonymousParts.put(path,part);
        }
        // Preserve arbitrary whitespace/entity encoding around legitimate
        // URL attributes, but never allocate unbounded input tokens. This
        // budget only chooses whether an individual URL spelling can be
        // matched to an admitted alias, not how much source is rendered.
        result.aliasBudget=(int)Math.min(Integer.MAX_VALUE-8L,Math.max(4096L,16L*result.aliasBudget+256L));
        return result;
    }
    /** A nested entity has its own boundary and root. Alternatives are mutually
     * exclusive representations of the same content, not conflicting resource
     * addresses. Retain the last usable HTML alternative without admitting
     * resources belonging only to an unselected representation. */
    private record Entity(String id,Part leaf,Group nested,URI container){
        Part root(){return nested==null?leaf:nested.chosen().root();}
        URI rootAddress(URI context){
            if(nested==null)return leaf.location()==null?null:context.resolve(leaf.location());
            URI base=container==null?context:context.resolve(container);
            URI address=nested.rootAddress(base);
            return address==null&&container!=null?base:address;
        }
        BoundGroup bind(URI location,URI context){
            if(nested==null){
                Part p=new Part(leaf.file(),leaf.mime(),leaf.charset(),location,leaf.contentId());
                return new BoundGroup(p,List.of(p));
            }
            BoundGroup group=nested.bind(location,context);
            Part selected=group.root();
            if(id==null||id.equals(selected.contentId()))return group;
            ArrayList<Part> all=new ArrayList<>(group.parts());
            // A container's CID denotes the selected representation's exact
            // bytes; it does not grant another address or a filesystem path.
            all.add(new Part(selected.file(),selected.mime(),selected.charset(),null,id));
            return new BoundGroup(selected,all);
        }
    }
    private record BoundGroup(Part root,List<Part> parts){}
    private record Group(Entity chosen,List<Entity> children){
        URI rootAddress(URI context){return chosen.rootAddress(context);}
        BoundGroup bind(URI rootAddress,URI enclosingContext){
            URI context=rootAddress==null?enclosingContext:rootAddress;
            ArrayList<Part> parts=new ArrayList<>();
            Part root=null;
            for(Entity entity:children){
                URI location=entity==chosen?rootAddress:entity.rootAddress(context);
                BoundGroup bound=entity.bind(location,context);
                if(entity==chosen)root=bound.root();
                parts.addAll(bound.parts());
            }
            return new BoundGroup(root,parts);
        }
    }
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
                    entity=new Entity(id,null,nestedGroup,address);
                }else{
                    File staged=sink.store(decoded);
                    Part part=new Part(staged,mime,parameter(content,"charset"),address,id);
                    entity=new Entity(id,part,null,null);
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
        ArrayList<Entity> retained=new ArrayList<>();
        for(Entity child:children)if(!"multipart/alternative".equals(kind)||child==chosen)retained.add(child);
        return new Group(chosen,List.copyOf(retained));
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
