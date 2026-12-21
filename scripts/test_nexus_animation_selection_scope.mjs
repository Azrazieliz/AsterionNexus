// Wiring regression only. Physical audio, timing and touch are qualified on the release phone.
import { readFileSync } from "node:fs";
import assert from "node:assert/strict";
const src = (file) => readFileSync(new URL("../app/src/main/java/com/asterion/nexus/" + file + ".kt", import.meta.url), "utf8");

function check(playback, result, editorial, director, consent, assert) {
    // All remembers, coroutine scopes, audio focus and CancellationSignals must be below
    // the replaceable group. Merely restarting frame decoding leaves old audio/bitmaps.
    const scope = playback.indexOf("key(pin,plan,shot,draft?.receipt,repeatCut?.edit,repeatCut?.sha,expectedSaved,expectedSelection)");
    const leaf = playback.indexOf("private fun BoundAnimationPlayback(");
    assert(scope >= 0 && scope < leaf, "changing a cut or exact output must dispose the complete player");
    assert(playback.slice(scope,leaf).includes("BoundAnimationPlayback(pin,plan,shot,enabled,draft,repeatCut,soundExpected,expectedSaved,expectedSelection,onVerifiedShot)"));
    for (const effect of ["var picture by remember", "rememberNexusPlaybackAudio", "LaunchedEffect(plan,playback,enabled)"])
        assert(playback.indexOf(effect) > leaf, effect + " outlives the selected cut");
    const reopen = playback.indexOf("val result=NexusIntegratedResults.sequence(app,pin,plan)");
    const identity = playback.indexOf("check(expectedSaved==null||result.saved==expectedSaved)", reopen);
    const decode = playback.indexOf("NexusIntegratedResults.verify(result.file,result.saved,signal)", reopen);
    assert(reopen >= 0 && identity > reopen && identity < decode, "check the selected output before decoding or playing it");
    assert(result.includes("AnimationPlayback(binding,plan,0,true,expectedSaved=f,expectedSelection=opened.selection)"), "Saved results must carry the selected artifact");
    assert(result.includes("NexusAnimationEditorialPanel(binding,plan,opened.selection)"));
    assert(editorial.includes("expected=selection)") && editorial.includes("expected?.requireExact(saved)"));
    assert(editorial.includes("expectedSaved=artifact,expectedSelection=selection,onVerifiedShot="), "Cut review must pin pictures and soundtrack");
    assert(/AnimationPlayback\(review\.edition, result\.record\.getString\("plan"\), 0, !busy, expectedSaved = result\.saved,\s*expectedSelection = checkNotNull\(review\.selection\)\)/.test(consent), "Control preview must pin the reviewed soundtrack");
    assert(director.includes("AnimationPlayback(pin,takeDigest,selected,idle,"), "Director must pass the selected cut");
}

check(src("NexusAnimationPlayback"), src("NexusResultPreview"), src("NexusAnimationEditorial"), src("NexusAnimationSequenceActivity"), src("NexusControlLibraryConsentActivity"), assert);
console.log("E04 selected-shot and exact saved-result playback wiring passes (not phone acceptance).");
