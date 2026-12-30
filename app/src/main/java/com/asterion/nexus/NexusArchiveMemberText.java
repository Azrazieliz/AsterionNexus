package com.asterion.nexus;

import android.content.Context;
import android.os.CancellationSignal;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.ZipEntry;

/** A ZIP member remains part of its exact archive. Neither reading nor
 * finding text extracts a Library file, establishes a new source location,
 * executes source text/markup, or grants another archive member. */
final class NexusArchiveMemberText {
    private static final Set<String> PLAIN=Set.of("txt","md","markdown","log","json","jsonl","xml","yaml","yml","ini","cfg","conf",
        "csv","tsv","java","kt","kts","js","ts","py","rs","c","cpp","h","hpp","css","sql","sh","toml","properties",
        "srt","vtt","nfo","bat","cmd","ps1","rb","go","lua","tex");
    private NexusArchiveMemberText(){}
    static boolean witness(String value){return value!=null&&value.matches("[0-9a-f]{64}");}
    static String kind(String path){
        if(path==null||path.isEmpty()||path.endsWith("/")||path.indexOf(0)>=0)return null;
        String leaf=path.substring(path.lastIndexOf('/')+1).toLowerCase(Locale.ROOT);
        if(Set.of("readme","license","copying","changelog","authors","notice","version").contains(leaf))return "text";
        int dot=leaf.lastIndexOf('.');
        if(dot<0)return null;
        String ext=leaf.substring(dot+1);
        if(PLAIN.contains(ext))return "text";
        if(Set.of("html","htm","xhtml","rtf").contains(ext))return ext;
        return null;
    }
    record Selection(long ordinal,String path,long bytes,long crc,String kind,String witness){
        Selection{
            if(ordinal<1||path==null||bytes<0||crc<0||crc>0xffffffffL||!Objects.equals(NexusArchiveMemberText.kind(path),kind)||
                !NexusArchiveMemberText.witness(witness))throw new IllegalArgumentException("Invalid archive text member");
        }
        String label(){return NexusArchiveInspection.literal(path);}
    }
    static Selection selection(long ordinal,ZipEntry entry){
        if(entry==null||entry.isDirectory())return null;
        String kind=kind(entry.getName());
        if(kind==null||entry.getSize()<0||entry.getCrc()<0)return null;
        String path=entry.getName();
        String witness=NexusOriginalStore.sourceKey("nexus-archive-text-member/1:"+ordinal+":"+path.length()+":"+path+
            ":"+entry.getSize()+":"+entry.getCrc()+":"+kind);
        return new Selection(ordinal,path,entry.getSize(),entry.getCrc(),kind,witness);
    }
    static NexusOfficeTextStream open(Context c,NexusZipBrowser archive,Selection selected)throws Exception{
        Selection live=archive.textMember(selected.ordinal());
        if(!selected.equals(live))throw new IOException("Selected archive member changed");
        NexusOfficeTextStream opened=NexusOfficeTextStream.archiveText(c,()->archive.textStream(selected),selected.bytes(),selected.kind());
        boolean ok=false;
        try{
            if(opened.rawSourceSha()==null||!witness(opened.rawSourceSha())||
                !selected.equals(archive.textMember(selected.ordinal())))throw new IOException("Incomplete archive member verification");
            ok=true;return opened;
        }finally{if(!ok)opened.close();}
    }
    /** A literal match in the selected member's complete checked text
     * projection. Search is never applied to archive names, other members,
     * cached snippets or an external service. */
    record Hit(int page,NexusBookIndex.Anchor anchor){}
    private static boolean validQuery(String query){
        if(query==null||query.isBlank()||query.length()>NexusPlainBoundary.LIMIT||query.indexOf(0)>=0)return false;
        for(int i=0;i<query.length();i++){
            char c=query.charAt(i);
            if(Character.isHighSurrogate(c)){
                if(i+1>=query.length()||!Character.isLowSurrogate(query.charAt(++i)))return false;
            }else if(Character.isLowSurrogate(c))return false;
        }
        return true;
    }
    static boolean canFind(String query){return validQuery(query);}
    private static int first(String text,String query,int from,int until,CancellationSignal signal){
        int end=Math.min(until,text.length()-query.length()+1);
        for(int i=Math.max(0,from);i<end;i++){
            if((i&1023)==0){
                signal.throwIfCanceled();
                if(Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException("Archive text search cancelled");
            }
            if(Character.isLowSurrogate(text.charAt(i)))continue;
            if(text.regionMatches(true,i,query,0,query.length())){
                int after=i+query.length();
                if(after>=text.length()||!Character.isLowSurrogate(text.charAt(after)))return i;
            }
        }
        return -1;
    }
    private static String excerpt(String text,int from,int until){
        int a=Math.max(0,from-72),b=Math.min(text.length(),until+72);
        if(a>0&&Character.isLowSurrogate(text.charAt(a)))a--;
        if(b<text.length()&&Character.isLowSurrogate(text.charAt(b)))b++;
        return text.substring(a,b);
    }
    static String prefix(String page){
        int n=Math.min(page.length(),NexusPlainBoundary.LIMIT-1);
        if(n<page.length()&&Character.isLowSurrogate(page.charAt(n)))n++;
        return page.substring(0,n);
    }
    private static Hit local(int page,String text,String query,CancellationSignal signal){
        int at=first(text,query,0,text.length(),signal);
        if(at<0)return null;
        String match=text.substring(at,at+query.length());
        int offset=text.substring(0,at).getBytes(StandardCharsets.UTF_8).length;
        return new Hit(page,new NexusBookIndex.Anchor(match,excerpt(text,at,at+query.length()),"verified_archive_member_text",
            "complete_member_bytes_crc_sha",offset,match.getBytes(StandardCharsets.UTF_8).length));
    }
    private static Hit seam(int page,String text,String next,String query,CancellationSignal signal){
        if(query.length()<2||text.isEmpty()||next==null||next.isEmpty())return null;
        int from=Math.max(0,text.length()-query.length()+1),head=Math.min(next.length(),query.length()-1);
        if(from>0&&Character.isLowSurrogate(text.charAt(from)))from--;
        if(head<next.length()&&Character.isLowSurrogate(next.charAt(head)))head++;
        String prefix=text.substring(from),window=prefix+next.substring(0,head);
        // An occurrence wholly within either adjacent page must not be
        // attributed to the other one.
        int lower=Math.max(0,prefix.length()-query.length()+1);
        int at=first(window,query,lower,prefix.length(),signal);
        if(at<0||at+query.length()<=prefix.length())return null;
        String match=window.substring(at,at+query.length());
        int actualStart=from+at,split=prefix.length()-at;
        if(split<=0||split>=match.length())return null;
        return new Hit(page,new NexusBookIndex.Anchor(match,excerpt(window,at,at+query.length()),"verified_archive_member_boundary",
            "complete_member_bytes_crc_sha",text.substring(0,actualStart).getBytes(StandardCharsets.UTF_8).length,
            match.getBytes(StandardCharsets.UTF_8).length,split));
    }
    static Hit indexPage(int page,String text,String next,String query,CancellationSignal signal)throws IOException{
        if(page<0||!validQuery(query)||text==null)throw new IOException("Invalid archive text query");
        signal.throwIfCanceled();
        Hit hit=local(page,text,query,signal);
        return hit!=null?hit:seam(page,text,next,query,signal);
    }
    static Hit findPage(NexusOfficeTextStream projection,int page,String query,CancellationSignal signal)throws IOException{
        if(!validQuery(query)||page<0||page>=projection.count())throw new IOException("Invalid archive text query");
        signal.throwIfCanceled();String text=projection.page(page);
        Hit hit=local(page,text,query,signal);
        return hit!=null||page>=projection.count()-1?hit:seam(page,text,projection.page(page+1),query,signal);
    }
    static String hitWitness(Hit hit){
        var a=hit.anchor();String match=a.matched(),excerpt=a.excerpt();
        return NexusOriginalStore.sourceKey("archive-text-hit/1:"+hit.page()+":"+match.length()+":"+match+":"+
            excerpt.length()+":"+excerpt+":"+a.byteOffset()+":"+a.byteLength()+":"+a.splitUnits()+":"+a.method()+":"+a.coverage());
    }
    /** A page of hits is a UI/window budget, not a limit on document size.
     * A long no-match search is cancellable and keeps at most two text
     * pages resident; later/earlier queries resume at their exact page. */
    static List<Hit> find(NexusOfficeTextStream projection,String query,int first,int until,boolean reverse,int limit,
                          CancellationSignal signal)throws IOException{
        if(first<0||until<first||until>projection.count()||limit<1||!validQuery(query))throw new IOException("Invalid archive member search window");
        ArrayList<Hit> hits=new ArrayList<>();
        for(int page=reverse?until-1:first;page>=first&&page<until&&hits.size()<limit;page+=reverse?-1:1){
            signal.throwIfCanceled();
            if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Archive text search cancelled");
            Hit found=findPage(projection,page,query,signal);if(found!=null)hits.add(found);
        }
        return hits;
    }
}
