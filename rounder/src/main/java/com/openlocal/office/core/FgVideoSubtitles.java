package com.openlocal.office.core;

import android.content.Context;
import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.util.UnstableApi;
import java.util.*;

/** External subtitle admission: exact video basename, same authenticated
 * directory and known subtitle format. Extra episode/edition tokens never
 * match by similarity. Language qualifiers are metadata, not content proof. */
@UnstableApi
public final class FgVideoSubtitles {
    private FgVideoSubtitles(){}
    record Label(String mime,String language,String title){}
    static Label label(String stem,String candidate){
        String lower=candidate.toLowerCase(Locale.ROOT);
        String expected=stem.toLowerCase(Locale.ROOT)+".";
        if(!lower.startsWith(expected))return null;
        int extension=lower.lastIndexOf('.');
        if(extension<stem.length())return null;
        String suffix=extension==stem.length()?"":lower.substring(stem.length()+1,extension);
        String mime=switch(lower.substring(extension+1)){
            case "srt"->"application/x-subrip";
            case "ass","ssa"->"text/x-ssa";
            case "vtt"->"text/vtt";
            case "ttml"->"application/ttml+xml";
            default->null;
        };
        if(mime==null)return null;
        boolean embedded=suffix.endsWith(".embedded");
        String qualifier=embedded?suffix.substring(0,suffix.length()-".embedded".length()):suffix;
        String language=switch(qualifier){
            case "en","eng","english","en-us","en-gb","ovest","en.ovest","eng.ovest","english.ovest"->"en";
            case "ja","jpn","japanese"->"ja";
            case "ko","kor","korean"->"ko";
            case "zh","zho","chi","chinese"->"zh";
            case "fr","fra","fre","french"->"fr";
            case ""->null;
            default->null;
        };
        if(embedded&&language==null&&qualifier.matches("[a-z]{2,3}")){
            try{if(Locale.forLanguageTag(qualifier).getISO3Language().length()==3)language=qualifier;}catch(MissingResourceException ignored){}
        }
        if(!suffix.isEmpty()&&language==null)return null;
        return new Label(mime,language,embedded?language+" · Embedded text":suffix.contains("ovest")?"English · OVEST":suffix.isEmpty()?"External subtitles":suffix);
    }
    /** Retirement cannot discard an episode whose distinct external text
     * has not been carried into its new timeline. Unlike ordinary playback,
     * this checks the full potential companion extension set, not just
     * currently decodable labels. An incomplete catalogue is not a negative. */
    public static List<FgTeraboxSearchIndex.HomeMedia> assemblyCompanions(Context context,String scope,String path)throws java.io.IOException{
        int slash=path.lastIndexOf('/');
        String name=path.substring(slash+1);
        int dot=name.lastIndexOf('.');
        if(slash<0||dot<=0)throw new java.io.IOException("Video location unavailable");
        String directory=slash==0?"/":path.substring(0,slash),stem=name.substring(0,dot);
        var client=FgTeraboxClient.forScope(context,scope);client.requireScope(scope);
        try(var index=new FgTeraboxSearchIndex(context,client,scope,null)){
            if(index.retainedDirectoryPage(directory,"",1,0)==null)
                throw new java.io.IOException("Companion inventory has not been reconciled");
            var potential=index.subtitleSiblings(directory,stem);
            client.requireScope(scope);
            return potential;
        }
    }
    /** Exact recognised English sidecar metadata, including compatible
     * ASS/SSA and TTML ordinary playback; no filename similarity. */
    public static boolean englishCompanion(String videoPath,String candidate){
        String name=videoPath.substring(videoPath.lastIndexOf('/')+1);
        int dot=name.lastIndexOf('.');
        if(dot<=0)return false;
        Label l=label(name.substring(0,dot),candidate);
        return l!=null&&"en".equals(l.language());
    }
    public static boolean unresolvedAssemblyCompanions(Context context,String scope,String path)throws java.io.IOException{
        return !assemblyCompanions(context,scope,path).isEmpty();
    }
    /** Stable output qualifier for a plain SubRip track. A different or
     * unknown format, alternate filename token or duplicate language is not
     * interpreted as an equivalent track. */
    public static String assemblySrtKey(String videoPath,String candidate){
        return assemblyTextKey(videoPath,candidate,"application/x-subrip");
    }
    public static String assemblyTextKey(String videoPath,String candidate,String mime){
        String name=videoPath.substring(videoPath.lastIndexOf('/')+1);
        int dot=name.lastIndexOf('.');
        if(dot<=0)return null;
        Label l=label(name.substring(0,dot),candidate);
        if(l==null||!mime.equals(l.mime()))return null;
        int base=name.substring(0,dot).length(),extension=candidate.lastIndexOf('.');
        String suffix=extension<=base?"":candidate.substring(base+1,extension).toLowerCase(Locale.ROOT);
        if(suffix.endsWith(".embedded"))return suffix;
        return l.title().contains("OVEST")?"ovest":l.language()==null?"unlabelled":l.language();
    }

    public static List<MediaItem.SubtitleConfiguration> discover(Context context,Uri video){
        if(!FgTeraboxDocumentsProvider.AUTHORITY.equals(video.getAuthority()))return List.of();
        try{
            var file=FgTeraboxDocumentsProvider.scopedFile(video);
            if(FgTeraboxDocumentsProvider.revisionForUri(video)==null)return List.of();
            int slash=file.path.lastIndexOf('/');
            String name=file.path.substring(slash+1);
            int dot=name.lastIndexOf('.');
            if(dot<=0)return List.of();
            String directory=slash==0?"/":file.path.substring(0,slash),stem=name.substring(0,dot);
            var client=FgTeraboxClient.forScope(context,file.scope);client.requireScope(file.scope);
            List<MediaItem.SubtitleConfiguration> out=new ArrayList<>();
            try(var index=new FgTeraboxSearchIndex(context,client,file.scope,null)){
                for(var row:index.subtitleSiblings(directory,stem)){
                    if(!file.scope.equals(row.scope)||!directory.equals(row.parent)||row.size<=0)continue;
                    Label meta=label(stem,row.name);if(meta==null)continue;
                    Uri uri=row.uri();
                    if(FgTeraboxDocumentsProvider.revisionForUri(uri)==null)continue;
                    var builder=new MediaItem.SubtitleConfiguration.Builder(uri).setMimeType(meta.mime())
                        .setLabel(meta.title());
                    if(meta.language()!=null)builder.setLanguage(meta.language());
                    // Let the track selector prefer English, not an arbitrary
                    // conflicting subtitle or a version guessed from a file name.
                    out.add(builder.build());
                }
            }
            client.requireScope(file.scope);return List.copyOf(out);
        }catch(Exception unavailable){return List.of();}
    }
}
