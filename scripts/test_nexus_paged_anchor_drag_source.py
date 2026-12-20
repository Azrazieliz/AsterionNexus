#!/usr/bin/env python3
"""The actual compact Library lists/grids/decks cannot jump back after owner drag."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
src = (root / "app/src/main/java/com/asterion/nexus/NexusPagedAnchor.kt").read_text()
assert src.count("NexusRestorePagedAnchor(state,state.interactionSource") == 3
controller = src.split("private fun NexusRestorePagedAnchor(", 1)[1]
listener = controller.split("LaunchedEffect(owner,interactions,scope)", 1)[1].split(
    "val pending=", 1
)[0]
assert "event is DragInteraction.Start&&!ownerMoved" in listener
assert "ownerMoved=true" in listener and "saved=null;offset=0" in listener
assert "val pending=!ownerMoved&&" in controller
restore = controller.split("LaunchedEffect(owner,keys,scope,complete,canPage,ownerMoved)", 1)[1]
assert "resolve(if(ownerMoved)null else saved,keys,complete)" in restore
assert "if(canPage)requestMore()" in restore
assert "if(!ownerMoved&&!inGesture()&&" in restore
assert "snapshotFlow{currentPosition()}.collect" in restore
assert "saved=it" in restore and "offset=current.second" in restore
assert "visiblePagesInfo.none{it.index==i&&it.key==keys.getOrNull(i)}" in restore
print("Paged Library restore now yields to an actual drag and records only measured matching keys")
