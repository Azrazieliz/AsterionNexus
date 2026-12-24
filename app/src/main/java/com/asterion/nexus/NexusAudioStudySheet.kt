package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import java.io.ByteArrayOutputStream
import java.text.DateFormat
import java.util.Date

/** Informational, foreground-only snapshot. Does not confer a grant,
 * expose holdout details, or replace a fresh check of the signed document. */
internal object NexusAudioStudySheet {
    class Changed : IllegalArgumentException()

    data class Preview(
        val profile: String, val sheetSha: String, val recordings: List<Pair<String, String>>,
        val start: Long, val end: Long, val boundaries: String, val allowance: Long,
        val voiceTopology:NexusVoiceIntake.Topology?=null
    ) {
        fun excerptLabel(kind: NexusAudioExcerpt.Kind, sha: String, now: Long): String {
            if (now < start || now >= end) return "Check the study sheet again. Its permission is not current."
            val match = recordings.singleOrNull { it.second == sha }?.first
                ?: return "This WAV does not match a recording on the previewed sheet."
            return when {
                profile == "E05" && kind == NexusAudioExcerpt.Kind.SOUND ||
                    profile == "E06" && kind != NexusAudioExcerpt.Kind.SOUND && match == kind.title ->
                    "Exact WAV match on the previewed sheet: ${match.replace('-', ' ')}. Study rights are rechecked separately."
                else -> "This WAV does not match the selected role. Check the recording and interval."
            }
        }
    }

    fun recheck(preview: String?, current: String) {
        if (preview != null && current != preview) throw Changed()
    }

    fun inspect(profile: String, raw: ByteArray, independentOwnerPin: String, now: Long): Preview {
        val checked = when (profile) {
            "E05" -> NexusSoundApproval.read(raw, independentOwnerPin, now).let {
                Preview(profile, it.sheetSha, it.expectedRecordings(), it.start, it.end, it.boundaries,
                    it.maximumStorageBytes)
            }
            "E06" -> NexusVoiceApproval.read(raw, independentOwnerPin, now).let {
                Preview(profile, it.sheetSha, listOf("Speech" to it.speech, "Singing" to it.singing),
                    it.start, it.end, it.boundaries, it.maximumStorageBytes,it.topology)
            }
            else -> throw IllegalArgumentException()
        }
        val text = checked.boundaries
        require(text.isNotBlank() && NexusCorpusProtocol.utf8(text).size <= 2048 &&
            text.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() ||
                it == '\u2028' || it == '\u2029' })
        return checked
    }

    fun read(c: Context, profile: String, sheet: Uri, owner: String, signal: CancellationSignal): Preview {
        signal.throwIfCanceled()
        require(NexusCreatorWriting.local(c, sheet) && NexusCorpusProtocol.sha.matches(owner))
        val limit = when (profile) {
            "E05" -> NexusSoundApproval.MAX_BYTES
            "E06" -> NexusVoiceApproval.MAX_BYTES
            else -> throw IllegalArgumentException()
        }
        val out = ByteArrayOutputStream()
        val measured = NexusBaselineDocuments.reading(c, sheet, signal) {
            NexusBaselineDocuments.copy(it, out, limit.toLong(), signal::throwIfCanceled)
        }
        val preview = inspect(profile, out.toByteArray(), owner, System.currentTimeMillis())
        signal.throwIfCanceled()
        require(preview.sheetSha == measured.first && out.size().toLong() == measured.second)
        return preview
    }
}

@Composable
internal fun AudioStudyPreview(
    preview: NexusAudioStudySheet.Preview?, enabled: Boolean, check: () -> Unit
) {
    OutlinedButton(enabled = enabled, onClick = check) {
        Text(if (preview == null) "Check sheet before choosing audio" else "Check sheet again")
    }
    if (preview == null) {
        Text("Reads just the sheet, without keeping new access. No training.", style = MaterialTheme.typography.bodySmall)
        return
    }
    val dates = DateFormat.getDateTimeInstance()
    Text("Signature matched your fingerprint at last successful check", style = MaterialTheme.typography.titleSmall)
    Text("From ${dates.format(Date(preview.start))} until ${dates.format(Date(preview.end))}")
    Text("Private storage allowance: " + NexusCreatorSpans.label(preview.allowance))
    Text("Signed restrictions: " + preview.boundaries)
    var details by remember(preview.sheetSha) { mutableStateOf(false) }
    OutlinedButton(onClick = { details = !details }) {
        Text(if (details) "Hide fingerprints" else "Show expected recordings · ${preview.recordings.size}")
    }
    if (details) SelectionContainer {
        Text(buildString {
            append("Sheet SHA-256\n").append(preview.sheetSha)
            preview.recordings.forEach { (role, sha) ->
                append("\n\n").append(role.replace('-', ' ')).append(" · SHA-256\n").append(sha)
            }
        }, style = MaterialTheme.typography.bodySmall)
    }
    Text("Audio and labels still need checking. This is not a learning run or an independent evaluation.",
        style = MaterialTheme.typography.bodySmall)
}
