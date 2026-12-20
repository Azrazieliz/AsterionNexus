#!/usr/bin/env python3
"""Source contract for cancellation before opening a selected native result."""
from pathlib import Path

MAIN = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"


def check(source):
    owner = source.split("var mediaOpen by remember", 1)[1]
    guard, action = owner.split("fun openRetained(", 1)
    action = action.split("LaunchedEffect(filter,", 1)[0]
    assert "Lifecycle.Event.ON_PAUSE)mediaOpen?.cancel()" in guard
    assert "onDispose{mediaOpen?.cancel();lifecycle.removeObserver(observer)}" in guard
    assert "Lifecycle.State.RESUMED" in guard and "!isFinishing&&!isDestroyed" in guard
    assert action.index("!canOpenRetained())return") < action.index("scope.launch(start=CoroutineStart.UNDISPATCHED)")
    assert action.index("val uri=runInterruptible(Dispatchers.IO)") < action.index(
        "NexusIntegratedResults.resolve(applicationContext,exact).first==file")
    assert action.index("if(!canOpenRetained())return@launch") < action.index("NexusFileOpen.open(")
    assert "!NexusQueueParcel.inline(playback)" in action and "awaitPlaybackDispatch" in action
    assert "0,-1L,null,{request.isActive&&canOpenRetained()},finished)" in action
    assert "catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}" in action
    assert "finally{mediaOpen=null;busy=false}" in action
    assert 'Text("Stop opening")' in owner and "request.cancel()" in owner
    assert "onClick={openRetained(file)}" in owner


if __name__ == "__main__":
    check((MAIN / "NexusExecutableResultsActivity.kt").read_text())
    print("The exact selected native result cannot launch after Stop or leaving its screen.")
