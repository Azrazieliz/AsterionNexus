package com.openlocal.office.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Consumer-only KK snapshot selector. A selector is not a grant. A descriptor
 * pins the provider's object and mtime when the first link is resolved. */
final class FgIndexedDocument {
    static final String ROOT="/Apps/Koikatsu";
    private static final String SCOPE="[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
    private static final Pattern ID=Pattern.compile("tb4:(?:("+SCOPE+"):)?([A-Za-z0-9_-]+)\\.([1-9][0-9]{0,18})\\.([0-9a-f]{32})");
    private static final String ENCODED_ROOT=Base64.getUrlEncoder().withoutPadding()
        .encodeToString(ROOT.getBytes(StandardCharsets.UTF_8));
    final String scope,path,md5;
    final long size;
    private String pinnedScope;
    private long objectId,modified;
    private FgIndexedDocument(String scope,String path,long size,String md5){
        this.scope=scope;this.path=path;this.size=size;this.md5=md5;
    }
    static boolean isExact(String id){return id!=null&&id.startsWith("tb4:");}
    static FgIndexedDocument parse(String id)throws IOException{
        if(!isExact(id)||id.length()>8192)throw new IOException("Invalid indexed file");
        Matcher m=ID.matcher(id);
        if(!m.matches())throw new IOException("Invalid indexed selector");
        try{
            byte[] raw=Base64.getUrlDecoder().decode(m.group(2));
            if(!Base64.getUrlEncoder().withoutPadding().encodeToString(raw).equals(m.group(2)))
                throw new IOException("Noncanonical indexed path");
            String path=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString();
            if(!path.startsWith(ROOT+"/")||path.indexOf('\\')>=0||path.chars().anyMatch(Character::isISOControl))
                throw new IOException("Invalid indexed path");
            for(String part:path.substring(ROOT.length()+1).split("/",-1))
                if(part.isEmpty()||".".equals(part)||"..".equals(part))throw new IOException("Invalid indexed path segment");
            return new FgIndexedDocument(m.group(1),path,Long.parseLong(m.group(3)),m.group(4));
        }catch(IllegalArgumentException bad){throw new IOException("Invalid indexed document",bad);}
    }
    boolean matchesTree(String tree){
        return (scope==null?"tb:"+ROOT:"tb3:"+scope+":"+ENCODED_ROOT+".-1").equals(tree);
    }
    private static long canonical(String value)throws IOException{
        try{
            long n=Long.parseLong(value);
            if(n<=0||!Long.toString(n).equals(value))throw new IOException("Invalid indexed metadata");
            return n;
        }catch(NumberFormatException e){throw new IOException("Missing indexed metadata",e);}
    }
    synchronized void requireMatching(String account,String actualPath,String id,String extent,
                                      String seconds,String digest)throws IOException{
        long fs=canonical(id),mtime=canonical(seconds);
        if(account==null||!account.matches(SCOPE)||(scope!=null&&!scope.equals(account))||
           !path.equals(actualPath)||size!=canonical(extent)||!md5.equalsIgnoreCase(digest)||
           mtime>Long.MAX_VALUE/1000L||
           (pinnedScope!=null&&(!pinnedScope.equals(account)||objectId!=fs||modified!=mtime)))
            throw new IOException("Indexed original changed or cannot be verified");
        pinnedScope=account;objectId=fs;modified=mtime;
    }
    // Paths and scopes already exclude control characters; a delimiter cannot
    // alias two exact revisions. Never emitted as a URL or durable cache key.
    synchronized String boundRevision()throws IOException{
        if(pinnedScope==null)throw new IOException("Indexed selector lacks provider proof");
        return pinnedScope+"\n"+path+"\n"+objectId+"\n"+modified+"\n"+size+"\n"+md5;
    }
    static boolean fresh(long stamp,long now,long ttl){return stamp>0&&stamp<=now&&now-stamp<=ttl;}
}
