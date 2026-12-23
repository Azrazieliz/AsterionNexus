package com.openlocal.office.core;

/** TeraBox listings report Unix seconds; indexed metadata stores milliseconds.
 * Existing playback and preview records may contain either historical unit.
 * Only plausible modern Unix-second values are interpreted as legacy seconds.
 */
public final class FgCloudRevision {
    private FgCloudRevision(){}

    /** A provider may omit this evidence. Do not invent a hash from an
     * opaque non-MD5 token or discard a valid uppercase representation. */
    public static String checksum(String value){
        if(value==null||value.length()!=32)return null;
        for(int i=0;i<value.length();i++){
            char c=value.charAt(i);
            if(!(c>='0'&&c<='9'||c>='a'&&c<='f'||c>='A'&&c<='F'))return null;
        }
        return value.toLowerCase(java.util.Locale.ROOT);
    }

    /** Android JSONObject.optLong parses quoted digits via double. That can
     * silently turn a selected provider object into an adjacent one above
     * 2^53 or even saturate an overflowing integer at Long.MAX_VALUE. */
    public static long number(org.json.JSONObject row,String key,long unavailable){
        Object raw=row.opt(key);
        if(raw instanceof Long||raw instanceof Integer){
            long value=((Number)raw).longValue();
            return value<0L?unavailable:value;
        }
        if(!(raw instanceof String))return unavailable;
        String text=(String)raw;
        if(text.isEmpty()||text.length()>19)return unavailable;
        for(int i=0;i<text.length();i++){
            char digit=text.charAt(i);
            if(digit<'0'||digit>'9')return unavailable;
        }
        try{return Long.parseLong(text);}catch(NumberFormatException overflow){return unavailable;}
    }

    /** Provider revision evidence, not a byte digest or immutable CDN lease.
     * Retain both the object identity and the precise observed metadata. */
    public static final class IncompleteInitialRange extends java.io.IOException {
        private IncompleteInitialRange(){
            super("Provider returned only a prefix of the selected original");
        }
    }

    /** A CDN response failed to represent the already selected object. A fresh
     * independent route may be tried; this is not evidence that the file changed. */
    public static final class RepresentationMismatch extends java.io.IOException {
        public RepresentationMismatch(String message){super(message);}
    }

    public static final class Selection {
        public final String path;
        public final long objectId,size,modified;
        /** Optional checksum already observed for this exact revision, not an
         * authorization or a claim that the returned stream has been hashed. */
        public final String md5;
        public Selection(String path,long objectId,long size,long modified){
            this(path,objectId,size,modified,null);
        }
        public Selection(String path,long objectId,long size,long modified,String md5){
            if(path==null||!path.startsWith("/")||objectId<=0||size<0||modified<=0||
                (md5!=null&&!md5.matches("[0-9a-f]{32}")))
                throw new IllegalArgumentException("Invalid cloud revision");
            this.path=path;this.objectId=objectId;this.size=size;this.modified=canonicalMillis(modified);
            this.md5=md5;
        }
        /** Keep the admitted object and clock when the first exact lookup
         * contributes a checksum. A later observation cannot rebind it. */
        public Selection withObservedChecksum(String observed){
            if(observed==null||observed.equals(md5))return this;
            if(md5!=null)throw new IllegalArgumentException("Selected cloud checksum changed");
            return new Selection(path,objectId,size,modified,observed);
        }
        public boolean matches(String actualPath,long actualObject,long actualSize,long actualSeconds){
            return path.equals(actualPath)&&objectId==actualObject&&size==actualSize&&
                actualSeconds>0&&modified==fromProviderSeconds(actualSeconds);
        }
        public boolean matchesChecksum(String actual){
            return md5==null||actual!=null&&md5.equalsIgnoreCase(actual);
        }
        public void requireDetails(org.json.JSONObject details)throws java.io.IOException{
            Object checksum=details.opt("md5");
            if(number(details,"isdir",-1L)!=0||
                !matches(details.optString("path"),number(details,"fs_id",-1L),
                    number(details,"size",-1L),number(details,"server_mtime",-1L))||
                !matchesChecksum(checksum instanceof String?(String)checksum:null))
                throw new java.io.IOException("Selected cloud original changed or cannot be verified; reopen the folder");
        }
        /** Some CDNs cap an open-ended range. A correctly described prefix
         * still cannot be used as an original. Only this narrow case is a
         * candidate for a fresh whole-body read after revalidating the pin.
         * All other range checks remain mandatory in the caller. */
        public void rejectInitialPrefix(long offset,long first,long last,long total,long declared)
                throws IncompleteInitialRange{
            if(offset==0L&&first==0L&&last>=0L&&size>0L&&total==size&&last<size-1L&&
               (declared<0L||declared==last+1L))throw new IncompleteInitialRange();
        }
        public String suffix(){return size+"~"+objectId+"~"+modified+(md5==null?"":"~"+md5);}
    }

    /** Legacy documents contain length only. Missing observed version fields
     * are not fabricated; explicit version suffixes must be fully valid. */
    public static Selection parseSelection(String path,String extent){
        String[] parts=extent.split("~",-1);
        if(parts.length==1)return null;
        if(parts.length!=3&&parts.length!=4)throw new IllegalArgumentException("Invalid cloud revision suffix");
        return new Selection(path,Long.parseLong(parts[1]),Long.parseLong(parts[0]),Long.parseLong(parts[2]),
            parts.length==4?parts[3]:null);
    }
    public static long parseLength(String extent){
        String[] parts=extent.split("~",-1);
        if(parts.length!=1&&parts.length!=3&&parts.length!=4)throw new IllegalArgumentException("Invalid cloud extent");
        if(parts.length>=3&&(Long.parseLong(parts[1])<=0||Long.parseLong(parts[2])<=0||
            parts.length==4&&!parts[3].matches("[0-9a-f]{32}")))
            throw new IllegalArgumentException("Invalid cloud revision");
        long length=Long.parseLong(parts[0]);
        if(parts.length>=3&&length<0)throw new IllegalArgumentException("Invalid cloud revision length");
        return length;
    }
    public static long fromProviderSeconds(long seconds){
        return seconds>0 && seconds<=Long.MAX_VALUE/1000L ? seconds*1000L : 0L;
    }
    public static long canonicalMillis(long value){
        return value>=1_000_000_000L && value<100_000_000_000L ? fromProviderSeconds(value):value;
    }
    public static boolean matchesProviderSeconds(long seconds,long persisted){
        return seconds==0 || persisted==0 ||
            (seconds>0&&persisted>0&&(persisted==seconds||persisted==fromProviderSeconds(seconds)));
    }
}
