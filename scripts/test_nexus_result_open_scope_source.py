#!/usr/bin/env python3
"""Source contract for cancellation before opening a selected native result."""
from pathlib import Path
import re

MAIN = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"


def check(source):
    owner = source.split("var mediaOpen by remember", 1)[1]
    guard, action = owner.split("fun openRetained(", 1)
    action = action.split("LaunchedEffect(filter,", 1)[0]
    assert "Lifecycle.Event.ON_PAUSE)mediaOpen?.cancel()" in guard
    assert "onDispose{mediaOpen?.cancel();lifecycle.removeObserver(observer)}" in guard
    assert "Lifecycle.State.RESUMED" in guard and "!isFinishing&&!isDestroyed" in guard
    assert action.index("!canOpenRetained())return") < action.index("scope.launch(start=CoroutineStart.UNDISPATCHED)")
    read = re.search(r"val\s+\(uri,\s*director\)\s*=\s*runInterruptible\(Dispatchers.IO\)\s*\{(?P<proof>.*?)\n\s*\}",
                     action, re.S)
    assert read, "Resolve both possible viewers off the UI thread"
    proof = read.group("proof")
    exact = proof.index("NexusIntegratedResults.uri(applicationContext,file)")
    resolved = proof.index("val (current,source)=NexusIntegratedResults.resolve(applicationContext,exact)")
    verified = proof.index("require(current==file)")
    audio = proof.index("NexusGeneratedAudioPlayback.openUri(applicationContext,current) to")
    director = proof.index("NexusDirectorResultOpen.resolve(applicationContext,file,source)")
    assert exact < resolved < verified < audio < director, "Both viewers must use the exact selected Results receipt"
    live = action.index("if(!canOpenRetained())return@launch", read.end())
    for dispatch in ("startActivity(director.intent(", "NexusFileOpen.openPlaybackQueue(",
                     "startActivity(Intent(", "NexusFileOpen.open("):
        assert live < action.index(dispatch), f"{dispatch} must not launch after Stop or screen exit"
    assert 'putExtra("reader_selected_identity",file.writingReaderBinding().identity())' in action
    assert "!NexusQueueParcel.inline(playback)" in action and "awaitPlaybackDispatch" in action
    assert "0,-1L,null,{request.isActive&&canOpenRetained()},finished)" in action
    assert "catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}" in action
    assert "finally{mediaOpen=null;busy=false}" in action
    assert 'Text("Stop opening")' in owner and "request.cancel()" in owner
    assert "onClick={openRetained(file)}" in owner


def negative_controls(source):
    for marker in ("require(current==file)", "if(!canOpenRetained())return@launch",
                   "request.isActive&&canOpenRetained()", "Lifecycle.Event.ON_PAUSE)mediaOpen?.cancel()"):
        assert marker in source
        try:
            check(source.replace(marker, "REMOVED_GUARD", 1))
        except (AssertionError, ValueError):
            continue
        raise AssertionError(f"Regression check did not notice removal of {marker}")


if __name__ == "__main__":
    source = (MAIN / "NexusExecutableResultsActivity.kt").read_text()
    check(source)
    negative_controls(source)
    print("The exact selected native result cannot launch after Stop or leaving its screen.")
