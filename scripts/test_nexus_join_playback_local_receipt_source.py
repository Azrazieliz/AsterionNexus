#!/usr/bin/env python3
"""The actual join-preview player opens the verified, local-only selection URI."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
src = root / "app/src/main/java/com/asterion/nexus"
clip = (src / "NexusJoinClip.kt").read_text()
provider = (src / "NexusLibraryProvider.java").read_text()
readback_file = src / "NexusVerifiedJoinPlayback.kt"
assert "NexusLibraryProvider.uriForJoinPreview(app,item)" in clip
assert "Uri.fromFile(file)" not in clip
assert "else NexusCloudRetention.exactPreviewUri(app,item)" in clip
assert "extractor.setDataSource(app,uri,null)" in clip
assert "NexusClipPlayback(item.displayName,uri" in clip
assert "video.setVideoURI(source.uri)" in (src / "NexusVideoClipPreview.kt").read_text()
assert '.appendQueryParameter("joinPreview",item.registeredSelectionKey())' in provider
assert "uri.equals(joinPreview?uriForJoinPreview(context,item):uriForLocalReceipt(context,item))" in provider
assert 'if(joinPreview||uri.getQueryParameter("localReceipt")!=null)' in provider
local = provider.split("if(localOnly(getContext(),uri))", 1)[1].split(
    'if(uri.getQueryParameter("location")!=null', 1
)[0]
assert "NexusVerifiedJoinPlayback.open(getContext(),registry,item,uri,signal)" in local
assert "NexusCloudRetention" not in local
readback = readback_file.read_text()
assert "Os.fstat(opened.fileDescriptor)" in readback
assert "Os.lstat(file.path)" in readback
assert "selectedOriginal(context,uri).registeredSelectionKey()==selection" in readback
assert "readback.verify(selection,before,before.reusable(" in readback
assert "ParcelFileDescriptor.dup(opened.fileDescriptor)" in readback
assert "transfer(input,null,item.length,item.sha256,::active)" in readback
assert "Os.lseek(opened.fileDescriptor,0L,OsConstants.SEEK_SET)" in readback
assert "signal?.throwIfCanceled()" in readback and "opened.close()" in readback
print("Join preview exact local descriptor handoff: passed")
