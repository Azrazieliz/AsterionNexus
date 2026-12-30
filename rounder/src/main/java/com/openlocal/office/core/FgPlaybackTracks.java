package com.openlocal.office.core;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.widget.Toast;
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
import java.util.Map;
import java.util.Objects;

/** Selects actual available Media3 tracks without replacing the video source. */
@androidx.media3.common.util.UnstableApi
final class FgPlaybackTracks implements Player.Listener, AutoCloseable {
    private static final String OFF = "off";
    private static final int MAX_SAVED_KEYS = 192;
    private final Activity host;
    private final Player player;
    private final SharedPreferences preferences;
    private final String sourceKey;
    private String audioChoice, textChoice;
    private AlertDialog popup;
    private boolean closed;

    FgPlaybackTracks(Activity host, Player player, Uri original, String deviceTracks) {
        this.host = host;
        this.player = player;
        preferences = host.getSharedPreferences("nexus_video_tracks", Context.MODE_PRIVATE);
        sourceKey = sourceKey(host.getPackageName(), original, deviceTracks);
        audioChoice = read(C.TRACK_TYPE_AUDIO);
        textChoice = read(C.TRACK_TYPE_TEXT);
        // Prefer English for the ordinary video without overriding a retained
        // exact source choice. Media3 also honours default/forced flags.
        if(player.isCommandAvailable(Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS)){
            var params=player.getTrackSelectionParameters();
            player.setTrackSelectionParameters(params.buildUpon().setPreferredTextLanguage("en").build());
        }
        player.addListener(this);
    }

    private static String sourceKey(String packageName, Uri original, String deviceTracks) {
        if (!"content".equals(original.getScheme())) return null;
        List<String> path = original.getPathSegments();
        // Keep the existing key for immutable Nexus Library originals.
        if ((packageName + ".library").equals(original.getAuthority()) &&
            path.size() == 2 && "original".equals(path.get(0)) &&
            path.get(1).matches("[a-f0-9]{64}")) return path.get(1);
        if (!FgTeraboxDocumentsProvider.AUTHORITY.equals(original.getAuthority())) {
            if ((packageName + ".library").equals(original.getAuthority())) return null;
            // Only the off-main revision + read-grant check can supply
            // this digest. Never persist choices for a bare provider URI.
            return deviceSourceKey(original.toString(), deviceTracks);
        }
        try {
            var file = FgTeraboxDocumentsProvider.scopedFile(original);
            return cloudSourceKey(file.scope, file.path, file.size,
                FgTeraboxDocumentsProvider.revisionForUri(original));
        } catch (java.io.IOException | IllegalArgumentException unpinned) {
            return null;
        }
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

    private String key(int type) { return sourceKey + ":" + type; }

    private String read(int type) {
        if (sourceKey == null) return null;
        String raw;
        try { raw = preferences.getString(key(type), null); }
        catch (ClassCastException malformed) { return null; }
        if (raw == null) return null;
        String[] parts = raw.split(":", 2);
        if (parts.length != 2) return null;
        String value = parts[1];
        return value.matches("[a-f0-9]{64}") || (type == C.TRACK_TYPE_TEXT && OFF.equals(value)) ? value : null;
    }

    private static long time(Object entry) {
        if (!(entry instanceof String)) return Long.MIN_VALUE;
        String value = (String) entry;
        try { return Long.parseLong(value.substring(0, value.indexOf(':'))); }
        catch (RuntimeException bad) { return Long.MIN_VALUE; }
    }

    private void save(int type, String choice) {
        if (type == C.TRACK_TYPE_AUDIO) audioChoice = choice;
        else textChoice = choice;
        if (sourceKey == null) return;
        String selectedKey = key(type);
        SharedPreferences.Editor edit = preferences.edit();
        if (choice == null) { edit.remove(selectedKey).apply(); return; }
        Map<String, ?> existing = preferences.getAll();
        if (!existing.containsKey(selectedKey) && existing.size() >= MAX_SAVED_KEYS) {
            List<String> keys = new ArrayList<>(existing.keySet());
            keys.sort((a, b) -> Long.compare(time(existing.get(a)), time(existing.get(b))));
            for (int i = 0; i <= keys.size() - MAX_SAVED_KEYS; i++) edit.remove(keys.get(i));
        }
        edit.putString(selectedKey, System.currentTimeMillis() + ":" + choice).apply();
    }

    private static String identity(Tracks.Group group, int index) {
        Format f = group.getTrackFormat(index);
        return digestFields(group.getMediaTrackGroup().id, f.id, f.label, f.language,
            f.sampleMimeType, f.codecs, Integer.toString(f.roleFlags), Integer.toString(f.selectionFlags),
            Integer.toString(f.channelCount), Integer.toString(f.sampleRate));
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
                values.add(new Choice(group, index, identity(group, index)));
            }
        }
        return values;
    }

    private static Choice unique(Tracks tracks, int type, String identity) {
        if (identity == null || OFF.equals(identity)) return null;
        Choice found = null;
        for (Choice candidate : choices(tracks, type)) {
            if (!identity.equals(candidate.identity)) continue;
            if (found != null) return null;
            found = candidate;
        }
        return found;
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
        return null;
    }

    @Override public void onTracksChanged(Tracks tracks) {
        if (closed || tracks.isEmpty()) return;
        // Exact matches only. On fallback/reopen an unavailable selection is not
        // mapped by row ordinal and does not change the default of another title.
        Choice audio = unique(tracks, C.TRACK_TYPE_AUDIO, audioChoice);
        if(audioChoice==null)audio=originalAudio(tracks);
        Choice text = unique(tracks, C.TRACK_TYPE_TEXT, textChoice);
        if (audio != null) apply(C.TRACK_TYPE_AUDIO, false, audio);
        if (OFF.equals(textChoice) || text != null) apply(C.TRACK_TYPE_TEXT, OFF.equals(textChoice), text);
    }

    void open() {
        if (closed) return;
        Tracks tracks = player.getCurrentTracks();
        if (tracks.isEmpty()) { inform("Tracks aren’t available until the video opens."); return; }
        if (!player.isCommandAvailable(Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS)) {
            inform("This player can’t change tracks for the current video.");
            return;
        }
        show(new AlertDialog.Builder(host).setTitle("Playback tracks")
            .setItems(new String[]{"Audio language", "Subtitles"}, (dialog, position) ->
                pick(position == 0 ? C.TRACK_TYPE_AUDIO : C.TRACK_TYPE_TEXT))
            .setNegativeButton("Close", null));
    }

    private void pick(int type) {
        if (closed) return;
        Tracks snapshot = player.getCurrentTracks();
        List<Choice> offered = choices(snapshot, type);
        boolean subtitles = type == C.TRACK_TYPE_TEXT;
        if (offered.isEmpty()) {
            inform(subtitles ? "This video has no supported subtitles." : "This video has no supported audio tracks.");
            return;
        }
        int first = subtitles ? 2 : 1;
        String[] labels = new String[offered.size() + first];
        labels[0] = "Automatic";
        if (subtitles) labels[1] = "Off";
        int checked = subtitles && player.getTrackSelectionParameters().disabledTrackTypes.contains(type) ? 1 : 0;
        for (int i = 0; i < offered.size(); i++) {
            Choice choice = offered.get(i);
            labels[first + i] = choice.label(i + 1);
            if (choice.group.isTrackSelected(choice.index)) checked = first + i;
        }
        show(new AlertDialog.Builder(host).setTitle(subtitles ? "Subtitles" : "Audio language")
            .setSingleChoiceItems(labels, checked, (dialog, index) -> {
                dialog.dismiss();
                if (closed || !snapshot.equals(player.getCurrentTracks())) {
                    if (!closed) inform("Available tracks changed. Open Tracks to choose again.");
                    return;
                }
                boolean off = subtitles && index == 1;
                Choice selected = index >= first ? offered.get(index - first) : null;
                if (!apply(type, off, selected)) { inform("Track selection is unavailable."); return; }
                // A manual selection is safe for the current group even when
                // two streams cannot be told apart durably on a later reopen.
                String id = off ? OFF : selected != null && unique(snapshot, type, selected.identity) != null
                    ? selected.identity : null;
                save(type, id);
                if(index==0&&type==C.TRACK_TYPE_AUDIO){
                    Choice original=originalAudio(snapshot);
                    if(original!=null)apply(type,false,original);
                }
            }).setNegativeButton("Cancel", null));
    }

    private void show(AlertDialog.Builder builder) {
        if (closed || host.isFinishing() || host.isDestroyed()) return;
        if (popup != null) popup.dismiss();
        popup = builder.show();
    }

    private void inform(String message) { Toast.makeText(host, message, Toast.LENGTH_SHORT).show(); }

    @Override public void close() {
        closed = true;
        if (popup != null) { popup.dismiss(); popup = null; }
        player.removeListener(this);
    }

    private static final class Choice {
        final Tracks.Group group;
        final int index;
        final String identity;

        Choice(Tracks.Group group, int index, String identity) {
            this.group = group;
            this.index = index;
            this.identity = identity;
        }

        String label(int ordinal) {
            Format f = group.getTrackFormat(index);
            String language = f.language == null || "und".equals(f.language) ? ""
                : Locale.forLanguageTag(f.language).getDisplayName().trim();
            String title = f.label == null ? "" : f.label.trim();
            if (title.isEmpty()) title = language.isEmpty() ? "Language unspecified" : language;
            else if (!language.isEmpty() && !title.equalsIgnoreCase(language)) title += " · " + language;
            if ((f.selectionFlags & C.SELECTION_FLAG_FORCED) != 0) title += " · Forced";
            if ((f.roleFlags & C.ROLE_FLAG_COMMENTARY) != 0) title += " · Commentary";
            if ((f.roleFlags & C.ROLE_FLAG_DESCRIBES_VIDEO) != 0) title += " · Audio description";
            if ((f.roleFlags & C.ROLE_FLAG_CAPTION) != 0) title += " · Captions";
            return ordinal + ". " + title;
        }
    }
}
