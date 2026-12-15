package com.openlocal.office.core;

/** TeraBox listings report Unix seconds; indexed metadata stores milliseconds.
 * Existing playback and preview records may contain either historical unit.
 * Only plausible modern Unix-second values are interpreted as legacy seconds.
 */
public final class FgCloudRevision {
    private FgCloudRevision(){}

    /** Provider revision evidence, not a byte digest or immutable CDN lease.
     * Retain both the object identity and the precise observed metadata. */
    public static final class IncompleteInitialRange extends java.io.IOException {
        private IncompleteInitialRange(){
            super("Provider returned only a prefix of the selected original");
        }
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
        public boolean matches(String actualPath,long actualObject,long actualSize,long actualSeconds){
            return path.equals(actualPath)&&objectId==actualObject&&size==actualSize&&
                actualSeconds>0&&modified==fromProviderSeconds(actualSeconds);
        }
        public boolean matchesChecksum(String actual){
            return md5==null||actual!=null&&md5.equalsIgnoreCase(actual);
        }
        private static long integer(org.json.JSONObject details,String name){
            try{return Long.parseLong(details.optString(name,""));}
            catch(NumberFormatException malformed){return -1L;}
        }
        public void requireDetails(org.json.JSONObject details)throws java.io.IOException{
            Object checksum=details.opt("md5");
            if(integer(details,"isdir")!=0||
                !matches(details.optString("path"),integer(details,"fs_id"),
                    integer(details,"size"),integer(details,"server_mtime"))||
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
