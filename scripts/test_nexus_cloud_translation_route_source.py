#!/usr/bin/env python3
"""Check that the cloud File Details command opens the selected book's translation panel."""
from pathlib import Path

SOURCE = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
details = (SOURCE / "NexusFileDetails.kt").read_text()
cloud = (SOURCE / "NexusCloudActions.kt").read_text()
library = (SOURCE / "NexusLibraryProvider.java").read_text()
panel = (SOURCE / "NexusTranslationPanel.kt").read_text()

begin = details.index('text="Offline translation & book tools"')
end = details.index('text="Offline translation"', begin)
command = details[begin:end]
ordered = (
    "NexusCloudActions.withVerifiedOriginal(activity,uri,title?:\"Book\",type){item->",
    "if(visible())",
    "val exact=NexusLibraryProvider.uriForItem(activity,item)",
    "closeSheet()",
    "NexusTranslationPanel(activity,exact).show()",
)
positions = [command.index(item) for item in ordered]
assert positions == sorted(positions)
assert "showInternal(" not in command and "queue." not in command

begin = cloud.index("fun withVerifiedOriginal(")
end = cloud.index("progress.getButton(AlertDialog.BUTTON_NEGATIVE)", begin)
verification = cloud[begin:end]
assert "selectedBookRevision(uri)==null" in verification
assert "NexusCloudIdentity.selected(context,uri)" in verification
assert "NexusCloudIdentity.verifiedRegistration(context,requested)" in verification
assert "NexusCloudIdentity.verifySelected(context,uri,title,mime,requested," in verification
assert "if(!active(a)||stop.get())return@runOnUiThread" in verification
assert "result.onSuccess(complete)" in verification

begin = library.index("public static Uri uriForItem(")
end = library.index("static boolean retainedPin(",begin)
address = library[begin:end]
assert "item.locationId<=0" in address
assert "uriForCollection(context,item.sha256,item.locationId,false)" in address

begin = panel.index("fun show()")
end = panel.index("private fun <T> submit",begin)
opening = panel[begin:end]
assert "observe()" in opening and "queue." not in opening
print("Cloud File Details opens the verified selected book's Translation panel")
