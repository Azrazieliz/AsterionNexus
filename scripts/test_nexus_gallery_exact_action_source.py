#!/usr/bin/env python3
"""The actual shared Gallery action handoff cannot reuse an unbound folder URI."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
src = (root / "app/src/main/java/com/asterion/nexus/NexusGalleryViewer.kt").read_text()
dialog = src.split("internal fun NexusGalleryDialog(", 1)[1].split(
    "/** A single-pointer cross-axis gesture", 1
)[0]

assert "remember(target.key,target.uri){mutableStateOf<Uri?>(null)}" in dialog
assert "left!=null&&left.key==right.key&&left.uri==right.uri" in dialog
assert "latestCloudOriginal!==cloudOriginal||selectedKey!=slot.key||!sameSlot(latestTarget,slot)" in dialog
assert "if(cloudOriginal.value==null)cloudOriginal.value=exact" in dialog
assert "cloudOriginal.value.takeIf{selectedKey==slot.key&&sameSlot(current,slot)}" in dialog
assert dialog.count("onCloudOriginal=cloudHandoff(item)") == 2, "Both viewing modes must publish their selected decoder pin"
assert dialog.count("remember(item.key,item.uri){cloudOriginalFor(item)?:item.uri}") == 2
assert "cloudOriginalFor(metadataItem) else metadataItem.uri" in dialog
assert "NexusViewerMetadata(activity,metadataItem.copy(uri=exact)" in dialog
assert "NexusViewerMetadata(activity,metadataItem," not in dialog

decoder = src.split("private fun open(context:android.content.Context,uri:Uri,", 1)[1]
assert decoder.index("pin.bind(scope,path,hint,requested,row)") < decoder.index("selected.qualifiedRevision()")
assert decoder.index("revisionForUri(pinnedUri)") < decoder.index("onCloudOriginal(pinnedUri)")
print("Shared Gallery exact cloud file-action handoff: passed")
