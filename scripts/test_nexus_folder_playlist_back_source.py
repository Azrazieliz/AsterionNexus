#!/usr/bin/env python3
"""System Back and the visible Cancel retire the exact pending folder playlist."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
src = root / "app/src/main/java/com/asterion/nexus"
cloud = (src / "NexusCloudMediaPane.kt").read_text()
device = (src / "NexusDeviceFolders.kt").read_text()
for pane in (cloud,device):
    cancel = pane.split("fun cancelPlaylist(){",1)[1].split(
        "DisposableEffect(",1
    )[0]
    assert cancel.index("val ticket=preparingQueue?:return") < cancel.index("preparingQueue=null")
    assert "if(handoff.accepts(ticket))handoff.cancel()" in cancel
    assert 'TextButton(onClick=::cancelPlaylist){Text("Cancel")}' in pane
    assert "if(preparingQueue===ticket)preparingQueue=null" in pane

assert "BackHandler(enabled=preparingQueue!=null||selectionState.active)" in cloud
assert "if(preparingQueue!=null)cancelPlaylist() else selectedKeys=emptyList()" in cloud
assert "awaitPlaybackDispatch{finished->" in cloud
assert "openPlaybackQueue(activity,queue,index,position,cursor,{current()},finished)" in cloud
assert "BackHandler(enabled=preparingQueue!=null,onBack=::cancelPlaylist)" in device
assert "if(handoff.accepts(ticket)&&stillHere()" in device
print("Android Back cancels the exact pending TeraBox or device playlist before folder navigation")
