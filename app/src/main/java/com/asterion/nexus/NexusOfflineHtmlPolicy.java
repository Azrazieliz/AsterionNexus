package com.asterion.nexus;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;

/** The WebView sees a new, non-routable origin per document. Only literal
 * decoded project-relative paths and admitted saved MIME parts can be resolved
 * by the native read-only loader. No path is interpreted as a filesystem URI. */
final class NexusOfflineHtmlPolicy {
    private NexusOfflineHtmlPolicy(){}
    static String extension(String name){
        if(name==null)return "";
        String leaf=name.substring(name.lastIndexOf('/')+1);
        int dot=leaf.lastIndexOf('.');
        return dot<0?"":leaf.substring(dot+1).toLowerCase(Locale.ROOT);
    }
    static boolean supports(String mime,String name){
        String type=mime==null?"":mime.split(";",2)[0].trim().toLowerCase(Locale.ROOT);
        if(Set.of("text/html","application/xhtml+xml","application/x-mimearchive","application/x-mhtml").contains(type))return true;
        if(Set.of("message/rfc822","multipart/related").contains(type))return mhtml(name);
        return (type.isEmpty()||Set.of("application/octet-stream","text/plain","*/*","text/*").contains(type))
            &&Set.of("html","htm","xhtml","mht","mhtml").contains(extension(name));
    }
    static boolean mhtml(String name){return Set.of("mht","mhtml").contains(extension(name));}
    static boolean html(String mime){return "text/html".equals(mime)||"application/xhtml+xml".equals(mime);}
    static String mime(String path){
        return switch(extension(path)){
            case "html","htm"->"text/html";case "xhtml"->"application/xhtml+xml";
            case "css"->"text/css";case "js","mjs"->"text/javascript";case "json"->"application/json";
            case "svg","svgz"->"image/svg+xml";case "png"->"image/png";
            case "jpg","jpeg"->"image/jpeg";case "gif"->"image/gif";case "webp"->"image/webp";
            case "avif"->"image/avif";case "ico"->"image/x-icon";case "bmp"->"image/bmp";
            case "woff"->"font/woff";case "woff2"->"font/woff2";case "ttf"->"font/ttf";
            case "otf"->"font/otf";case "eot"->"application/vnd.ms-fontobject";
            case "mp3"->"audio/mpeg";case "wav"->"audio/wav";case "ogg","oga"->"audio/ogg";
            case "opus"->"audio/opus";case "m4a"->"audio/mp4";case "flac"->"audio/flac";case "aac"->"audio/aac";
            case "mp4","m4v"->"video/mp4";case "webm"->"video/webm";case "ogv"->"video/ogg";
            case "vtt"->"text/vtt";case "xml"->"application/xml";case "csv"->"text/csv";
            case "tsv"->"text/tab-separated-values";case "txt"->"text/plain";case "wasm"->"application/wasm";
            // Authored local applications commonly load data and models as
            // bytes with fetch(). A scope-authorized Asterion package remains
            // an opaque payload, never an executable WebView document.
            case "map","gltf"->"application/json";
            default->null;
        };
    }
    /** Opaque project data are never admitted by extension in the ordinary
     * unscoped viewer. The exact selected project archive or an explicit
     * directory grant can provide them as nonnavigable bytes only. */
    static String projectMime(String path,boolean projectGranted){
        String known=mime(path);if(known!=null||!projectGranted)return known;
        return Set.of("bin","dat","asterion","astk","asta","glb").contains(extension(path))?"application/octet-stream":null;
    }
    /** Decode only the already verified compressed SVG payload; caller
     * streams it to a resource-accounted private display file. */
    static InputStream svgz(InputStream source)throws IOException{
        try{return new java.util.zip.GZIPInputStream(source);}
        catch(IOException invalid){source.close();throw invalid;}
    }
    static boolean safeMime(String type){
        if(type==null)return false;
        return type.startsWith("image/")||type.startsWith("font/")||type.startsWith("audio/")||type.startsWith("video/")
            || Set.of("text/html","application/xhtml+xml","text/css","text/javascript","application/javascript",
                "application/x-javascript","application/json","application/xml","text/xml","text/plain","text/csv",
                "text/tab-separated-values","text/vtt","application/wasm","application/octet-stream","application/font-woff",
                "application/vnd.ms-fontobject","application/x-font-ttf","application/x-font-opentype").contains(type);
    }
    static String type(String value){
        if(value==null)return null;
        String t=value.split(";",2)[0].trim().toLowerCase(Locale.ROOT);
        return t.matches("[a-z0-9.+-]+/[a-z0-9.+-]+")?t:null;
    }
    /** Literal source paths are not percent-decoded a second time. Reject
     * traversal, scope-changing separators, hidden files and control chars.
     * A dot in an ordinary filename/extension remains valid. */
    static String literal(String relative)throws IOException{
        if(relative==null||relative.isEmpty()||relative.charAt(0)=='/'||relative.indexOf('\\')>=0)
            throw new IOException("Outside the selected web project");
        String[] parts=relative.split("/",-1);
        for(String part:parts){
            if(part.isEmpty()||part.startsWith(".")||part.indexOf(':')>=0)
                throw new IOException("Outside the selected web project");
            for(int i=0;i<part.length();i++)if(Character.isISOControl(part.charAt(i)))
                throw new IOException("Unsafe local web resource name");
        }
        return relative;
    }
    private static String decode(String encoded)throws IOException{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        for(int i=0;i<encoded.length();){
            char c=encoded.charAt(i);
            if(c=='%'){
                if(i+2>=encoded.length())throw new IOException("Malformed resource URL");
                int a=Character.digit(encoded.charAt(i+1),16),b=Character.digit(encoded.charAt(i+2),16);
                if(a<0||b<0)throw new IOException("Malformed resource URL");
                int value=(a<<4)|b;
                if(value=='/'||value=='\\')throw new IOException("Encoded path separator");
                bytes.write(value);i+=3;
            }else{
                int cp=encoded.codePointAt(i);byte[] raw=new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8);
                bytes.write(raw,0,raw.length);i+=Character.charCount(cp);
            }
        }
        try{return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString();}
        catch(CharacterCodingException invalid){throw new IOException("Invalid resource URL encoding",invalid);}
    }
    static URI uri(String url)throws IOException{
        try{return URI.create(url);}
        catch(IllegalArgumentException invalid){throw new IOException("Invalid resource URL",invalid);}
    }
    static boolean own(URI url,String host){
        return "https".equals(url.getScheme())&&host.equals(url.getHost())&&url.getRawUserInfo()==null
            &&url.getPort()==-1;
    }
    static String relative(URI url,String host)throws IOException{
        if(!own(url,host))throw new IOException("Outside the selected web project");
        String raw=url.getRawPath();
        if(raw==null||!raw.startsWith("/")||raw.length()==1)throw new IOException("No local web resource selected");
        return literal(decode(raw.substring(1)));
    }
    static String localUrl(String host,String path)throws IOException{
        try{return new URI("https",host,"/"+literal(path),null).toASCIIString();}
        catch(java.net.URISyntaxException invalid){throw new IOException("Unsafe local web path",invalid);}
    }
    /** Absolute archived MIME addresses are treated as exact keys, not live
     * destinations. Fragments never select different original bytes. */
    static String archiveKey(URI url)throws IOException{
        String scheme=url.getScheme();
        if(!"http".equals(scheme)&&!"https".equals(scheme)||url.getHost()==null||url.getRawUserInfo()!=null)
            throw new IOException("Unsupported saved resource address");
        URI normal=url.normalize();
        String path=normal.getRawPath();
        return scheme.toLowerCase(Locale.ROOT)+"://"+url.getHost().toLowerCase(Locale.ROOT)+
            (url.getPort()==-1?"":":"+url.getPort())+(path==null||path.isEmpty()?"/":path)+
            (normal.getRawQuery()==null?"":"?"+normal.getRawQuery());
    }
    static String archivedOrigin(URI url)throws IOException{
        archiveKey(url);
        return url.getScheme()+"://"+url.getHost()+(url.getPort()==-1?"":":"+url.getPort());
    }
    /** WebViews deliver media range requests to the native resource loader.
     * Support single byte ranges and report malformed/unsatisfiable ranges. */
    record Range(long start,long end){
        long length(){return end-start+1L;}
    }
    static Range range(String header,long size)throws IOException{
        if(header==null)return null;
        if(size<=0||!header.startsWith("bytes=")||header.indexOf(',')>=0)throw new IOException("Unsupported byte range");
        String[] slices=header.substring(6).split("-",-1);
        if(slices.length!=2||slices[0].isEmpty()&&slices[1].isEmpty()||
            !slices[0].matches("[0-9]*")||!slices[1].matches("[0-9]*"))throw new IOException("Invalid byte range");
        try{
            if(slices[0].isEmpty()){
                long suffix=Long.parseLong(slices[1]);
                if(suffix<=0)throw new IOException("Invalid byte range");
                return new Range(Math.max(0,size-suffix),size-1);
            }
            long start=Long.parseLong(slices[0]);
            long end=slices[1].isEmpty()?size-1:Math.min(size-1,Long.parseLong(slices[1]));
            if(start<0||start>=size||end<start)throw new IOException("Unsatisfiable byte range");
            return new Range(start,end);
        }catch(NumberFormatException malformed){throw new IOException("Invalid byte range",malformed);}
    }
    /** Pick the next maximal cached interval at the cursor, or precisely
     * the missing interval before the next retained segment. No refetch of
     * verified overlapping bytes merely because the new seek spans a gap. */
    record Slice(long start,long end,int retained){}
    static Slice nextSlice(long cursor,long finalByte,List<Range> retained)throws IOException{
        if(cursor<0||finalByte<cursor)throw new IOException("Invalid media interval");
        long best=-1,next=finalByte;int index=-1;
        for(int i=0;i<retained.size();i++){
            Range r=retained.get(i);
            if(r.start<0||r.end<r.start)throw new IOException("Invalid retained media extent");
            if(r.start<=cursor&&r.end>=cursor&&r.end>best){best=r.end;index=i;}
            else if(r.start>cursor)next=Math.min(next,r.start-1);
        }
        return index>=0?new Slice(cursor,Math.min(best,finalByte),index):new Slice(cursor,next,-1);
    }
    static String csp(Collection<String> savedOrigins){return csp(savedOrigins,Set.of());}
    static String csp(Collection<String> savedOrigins,Collection<String> virtualBaseOrigins){
        // External origins are never ordinary web permissions; at most they
        // admit exact parts embedded in a mounted MHTML. All requests still
        // pass the native closed-world interceptor, with network blocked.
        StringBuilder sources=new StringBuilder("'self' data: blob:");
        if(!savedOrigins.isEmpty())sources.append(" cid:");
        for(String origin:new TreeSet<>(savedOrigins)){
            try{if(origin.equals(archivedOrigin(uri(origin))))sources.append(' ').append(origin);}
            catch(IOException ignored){}
        }
        StringBuilder bases=new StringBuilder("'self'");
        for(String origin:new TreeSet<>(virtualBaseOrigins)){
            try{if(origin.equals(archivedOrigin(uri(origin)))&&origin.endsWith(".invalid"))bases.append(' ').append(origin);}
            catch(IOException ignored){}
        }
        return "default-src 'none'; script-src "+sources+" 'unsafe-inline' 'unsafe-eval' 'wasm-unsafe-eval'; "+
            "style-src "+sources+" 'unsafe-inline'; img-src "+sources+"; font-src "+sources+"; media-src "+sources+"; "+
            "connect-src "+sources+"; frame-src 'none'; child-src 'none'; worker-src 'none'; object-src 'none'; "+
            "base-uri "+bases+"; form-action 'none'; manifest-src 'none'; prefetch-src 'none'; frame-ancestors 'none'; sandbox allow-scripts allow-same-origin";
    }
    private static String scriptLiteral(String value){
        // Encode all source characters as Unicode escapes. A saved address
        // cannot break out of a JavaScript string or supply authored code.
        StringBuilder out=new StringBuilder("\"");
        for(int i=0;i<value.length();i++){
            int c=value.charAt(i);out.append("\\u");for(int shift=12;shift>=0;shift-=4)out.append("0123456789abcdef".charAt((c>>shift)&15));
        }
        return out.append('"').toString();
    }
    /** Document-start batches retain exact archive aliases in a private
     * closure. Individual script messages stay below ordinary IPC sizes;
     * no archive roster is truncated. Unknown file/cid addresses fail before
     * the platform fetch/XHR; all synthetic requests remain native-fenced. */
    static List<String> archiveAliasScripts(Map<String,String> aliases){
        if(aliases.isEmpty())return List.of();
        ArrayList<String> scripts=new ArrayList<>();String key="__nexusArchiveAliasStage";
        scripts.add("Object.defineProperty(globalThis,'"+key+"',{value:new Map(),configurable:true});");
        StringBuilder batch=new StringBuilder();
        for(var alias:aliases.entrySet()){
            String addition="globalThis."+key+".set("+scriptLiteral(alias.getKey())+","+scriptLiteral(alias.getValue())+");";
            if(batch.length()>0&&batch.length()+addition.length()>64*1024){scripts.add(batch.toString());batch.setLength(0);}
            batch.append(addition);
        }
        if(batch.length()>0)scripts.add(batch.toString());
        scripts.add("(()=>{const aliases=globalThis."+key+";delete globalThis."+key+";"+
            "const translate=raw=>{if(typeof raw!=='string'||!/^\\s*(file|cid):/i.test(raw))return raw;"+
            "const hash=raw.indexOf('#'),literal=hash<0?raw:raw.slice(0,hash),target=aliases.get(literal);"+
            "return target===undefined?null:target+(hash<0?'':raw.slice(hash));};"+
            "const originalFetch=globalThis.fetch;if(typeof originalFetch==='function'){Object.defineProperty(globalThis,'fetch',{value:function(input,options){"+
            "const request=typeof Request!=='undefined'&&input instanceof Request;const raw=request?input.url:typeof URL!=='undefined'&&input instanceof URL?String(input):input;"+
            "const target=translate(raw);if(target===null)return Promise.reject(new TypeError('Saved resource unavailable'));"+
            "return Reflect.apply(originalFetch,globalThis,[target===raw?input:request?new Request(target,input):target,options]);},writable:false,configurable:false});}"+
            "if(typeof XMLHttpRequest!=='undefined'){const originalOpen=XMLHttpRequest.prototype.open;Object.defineProperty(XMLHttpRequest.prototype,'open',{value:function(method,address,...rest){"+
            "const target=translate(String(address));if(target===null)throw new TypeError('Saved resource unavailable');return Reflect.apply(originalOpen,this,[method,target,...rest]);},writable:false,configurable:false});}"+
            "})();");
        return scripts;
    }
    /** Installed by AndroidX at document start in every frame, before any
     * authored code. Block WebRTC/DataChannel/STUN and socket APIs which
     * are not necessarily part of WebView's resource interception path.
     * CSP separately prohibits workers, frames, forms and outside origins;
     * native WebView disables all unmatched network requests. */
    static final String DOCUMENT_START_LOCKDOWN =
        "(()=>{const names=['RTCPeerConnection','webkitRTCPeerConnection','mozRTCPeerConnection',"+
        "'RTCIceGatherer','RTCIceTransport','RTCDtlsTransport','RTCSctpTransport','RTCDataChannel',"+
        "'WebSocket','WebSocketStream','WebTransport','Worker','SharedWorker','BroadcastChannel','EventSource','open'];"+
        "for(const n of names){try{Object.defineProperty(globalThis,n,{value:undefined,writable:false,configurable:false});}catch(_){}}"+
        "for(const t of ['HTMLIFrameElement','HTMLFrameElement','HTMLObjectElement','HTMLEmbedElement'])"+
        "{try{const p=globalThis[t].prototype;for(const k of ['contentWindow','contentDocument'])Object.defineProperty(p,k,{value:null,writable:false,configurable:false});}catch(_){}}"+
        "for(const n of ['serviceWorker','sendBeacon','mediaDevices','usb','serial','bluetooth','hid','credentials'])"+
        "{try{Object.defineProperty(Navigator.prototype,n,{value:undefined,writable:false,configurable:false});}catch(_){}}"+
        "})();";
}
