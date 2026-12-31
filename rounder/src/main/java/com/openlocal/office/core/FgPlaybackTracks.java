package com.openlocal.office.core;

import android.app.Activity;
import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Selects actual available Media3 tracks without replacing the video source. */
@androidx.media3.common.util.UnstableApi
final class FgPlaybackTracks implements Player.Listener, AutoCloseable {
    private final Player player;
    private boolean closed;
    private boolean textEnabled=true;

    FgPlaybackTracks(Activity host, Player player, Uri original, String deviceTracks) {
        this.player=player;
        // Never restore a historically selected dub or subtitle language.
        if(player.isCommandAvailable(Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS)){
            var params=player.getTrackSelectionParameters();
            player.setTrackSelectionParameters(params.buildUpon().setPreferredTextLanguage("en").build());
        }
        player.addListener(this);
    }

    static String deviceSourceKey(String uri, String grantAndRevision) {
        if (uri == null || !uri.startsWith("content://") || grantAndRevision == null ||
            !grantAndRevision.matches("[a-f0-9]{64}")) return null;
        return "device-v1:" + digestFields(uri, grantAndRevision);
    }

    /** No filename/layout reuse: preserve a dub and subtitle only for the
     * account and exact revision the player validates before reading. */
    static String cloudSourceKey(String scope, String path, long size, FgCloudRevision.Selection revision) {
        if (scope == null || !scope.matches("[0-9a-f-]{36}") || revision == null ||
            !revision.path.equals(path) || size <= 0L || size != revision.size) return null;
        return "tb-v1:" + digestFields(scope, path, revision.suffix());
    }

    private static String digestFields(String... fields) {
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            for (String field : fields) {
                byte[] value = field == null ? null : field.getBytes(StandardCharsets.UTF_8);
                hash.update(Integer.toString(value == null ? -1 : value.length).getBytes(StandardCharsets.US_ASCII));
                hash.update((byte) ':');
                if (value != null) hash.update(value);
            }
            StringBuilder result = new StringBuilder(64);
            for (byte b : hash.digest()) {
                result.append(Character.forDigit((b & 255) >>> 4, 16));
                result.append(Character.forDigit(b & 15, 16));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static List<Choice> choices(Tracks tracks, int type) {
        List<Choice> values = new ArrayList<>();
        for (Tracks.Group group : tracks.getGroups()) {
            if (group.getType() != type) continue;
            for (int index = 0; index < group.length; index++) {
                if (!group.isTrackSupported(index)) continue;
                values.add(new Choice(group,index));
            }
        }
        return values;
    }

    private boolean apply(int type, boolean off, Choice choice) {
        if (closed || !player.isCommandAvailable(Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS)) return false;
        var current = player.getTrackSelectionParameters();
        var builder = current.buildUpon().clearOverridesOfType(type).setTrackTypeDisabled(type, off);
        if (choice != null) builder.setOverrideForType(new TrackSelectionOverride(
            choice.group.getMediaTrackGroup(), choice.index));
        var updated = builder.build();
        if (!Objects.equals(current, updated)) player.setTrackSelectionParameters(updated);
        return true;
    }

    /** Prefer positively identified original audio, never infer it from
     * "first track" or a particular language. A unique non-dub/non-commentary
     * main role is acceptable; conflicting or absent signals remain automatic. */
    private static Choice originalAudio(Tracks tracks){
        List<Choice> offered=choices(tracks,C.TRACK_TYPE_AUDIO);
        List<Choice> labelled=new ArrayList<>(),main=new ArrayList<>(),notDub=new ArrayList<>();
        boolean hasDub=false;
        for(Choice value:offered){
            Format f=value.group.getTrackFormat(value.index);
            String label=f.label==null?"":f.label.trim().toLowerCase(Locale.ROOT);
            boolean dub=(f.roleFlags&C.ROLE_FLAG_DUB)!=0||label.equals("dub")||label.endsWith(" dub")||label.endsWith(" dubbed");
            boolean commentary=(f.roleFlags&C.ROLE_FLAG_COMMENTARY)!=0||label.contains("commentary");
            hasDub|=dub;
            if(dub||commentary)continue;
            notDub.add(value);
            if(label.equals("original")||label.equals("original audio")||label.equals("original language")||label.startsWith("original "))
                labelled.add(value);
            if((f.roleFlags&C.ROLE_FLAG_MAIN)!=0)main.add(value);
        }
        if(labelled.size()==1)return labelled.get(0);
        if(labelled.isEmpty()&&main.size()==1)return main.get(0);
        if(labelled.isEmpty()&&main.isEmpty()&&hasDub&&notDub.size()==1)return notDub.get(0);
        // The container's default/first supported audio is the fallback
        // when there is no affirmative original-language designation.
        List<Choice> defaults=new ArrayList<>();
        for(Choice value:offered)if((value.group.getTrackFormat(value.index).selectionFlags&C.SELECTION_FLAG_DEFAULT)!=0)
            defaults.add(value);
        return defaults.isEmpty()?(offered.isEmpty()?null:offered.get(0)):defaults.get(0);
    }

    private static Choice englishSubtitle(Tracks tracks){
        Choice best=null;int rank=-1;
        for(Choice choice:choices(tracks,C.TRACK_TYPE_TEXT)){
            Format f=choice.group.getTrackFormat(choice.index);
            String language=f.language==null?"":f.language.toLowerCase(Locale.ROOT).replace('_','-');
            String label=f.label==null?"":f.label.toLowerCase(Locale.ROOT);
            boolean ovest=label.contains("ovest");
            if(!ovest&&!(language.equals("en")||language.equals("eng")||language.startsWith("en-")))continue;
            int value=(ovest?8:0)+((f.selectionFlags&C.SELECTION_FLAG_FORCED)==0?4:0)+((f.selectionFlags&C.SELECTION_FLAG_DEFAULT)!=0?2:0);
            if(value>rank){rank=value;best=choice;}
        }
        return best;
    }

    @Override public void onTracksChanged(Tracks tracks) {
        if(closed||tracks.isEmpty())return;
        Choice audio=originalAudio(tracks),text=englishSubtitle(tracks);
        if(audio!=null)apply(C.TRACK_TYPE_AUDIO,false,audio);
        apply(C.TRACK_TYPE_TEXT,!textEnabled||text==null,textEnabled?text:null);
    }

    boolean hasEnglishSubtitles(){return englishSubtitle(player.getCurrentTracks())!=null;}
    boolean subtitlesVisible(){return textEnabled&&hasEnglishSubtitles();}
    void toggleSubtitles(){
        if(!hasEnglishSubtitles())return;
        textEnabled=!textEnabled;
        onTracksChanged(player.getCurrentTracks());
    }

    @Override public void close(){
        closed=true;player.removeListener(this);
    }

    private static final class Choice {
        final Tracks.Group group;final int index;
        Choice(Tracks.Group group,int index){this.group=group;this.index=index;}
    }
}
