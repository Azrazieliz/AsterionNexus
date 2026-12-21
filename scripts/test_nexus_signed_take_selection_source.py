#!/usr/bin/env python3
"""All ordinary E04 playback/open/export starts from the same retained cut."""
from pathlib import Path

src=Path(__file__).resolve().parents[1]/"app/src/main/java/com/asterion/nexus"
read=lambda file:(src/(file+".kt")).read_text()
signed=read("NexusSignedAnimationTask")
file_view=read("NexusSignedE04FileView")
target=read("NexusDirectorResultOpen")
director=read("NexusAnimationSequenceActivity")
playback=read("NexusAnimationPlayback")
export=read("NexusAnimationSoundEditor")
preview=read("NexusResultPreview")

assert 'mutableStateOf<NexusDirectorResultOpen.Target?>' in signed, "Do not retain a plan lookup as if it were the finished result"
assert signed.index("NexusAnimationSequence.run(")<signed.index("NexusDirectorResultOpen.capture(")
assert "expectedSelection=result.selection" in signed and "open(result)" in signed
assert 'open:(NexusDirectorResultOpen.Target)->Unit' in file_view
assert 'mutableStateOf<NexusDirectorResultOpen.Target?>' in file_view
assert file_view.index("exact.run(app,signal)")<file_view.index("NexusIntegratedResults.verify(retained.file,retained.saved,signal)")<file_view.index("NexusDirectorResultOpen.capture(pin,key,retained)")
assert "open(result)" in file_view and "open(pin,project,result)" not in file_view
assert "NexusResultReference.save(c,selection.saved)" in target
assert 'NexusResultReference.reopen(c,"E04",reference)' in target
assert "selection.requireExact(exact)" in target
assert director.index("NexusDirectorResultOpen.restore(")<director.index("val lock=if(state.locked)")
assert "expectedSelection=openedSelection.takeIf" in director
assert "AnimationExport(pin,checkNotNull(original),take.cues.isNotEmpty(),idle," in director
assert playback.index("expectedSelection?.requireExact(result)")<playback.index("NexusIntegratedResults.verify(result.file,result.saved,signal)")
assert "expectedSelection){" in playback[playback.index("key(pin,plan,shot"):playback.index("private fun BoundAnimationPlayback")]
assert export.index("val saved=NexusIntegratedResults.sequence(app,pin,plan)")<export.index("expectedSelection?.requireExact(saved)")<export.index("NexusIntegratedResults.verify(saved.file,saved.saved,signal)")
assert "requestScope+it.name" in export and "requestScope+document.name" in export
assert "NexusDirectorResultOpen.capture(binding,plan," in preview and "opened.intent(host)" in preview
print("Signed E04 pins the retained picture and soundtrack before preview, Director and export.")
