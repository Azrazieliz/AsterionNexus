#!/usr/bin/env python3
"""The metadata ancestor must not detach when the first row starts scrolling."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
src = root / "app/src/main/java/com/asterion/nexus"
gallery = (src / "NexusGalleryViewer.kt").read_text()
viewer, observer = gallery.split("internal fun Modifier.nexusMetadataGesture(", 1)
observer = observer.split("\n@Composable", 1)[0]
assert ".nexusMetadataGesture(horizontal," in viewer
assert "&&!scrolling&&current!=null" in viewer
assert "scrolling=list.isScrollInProgress||transferred!=null" in viewer
assert "if(!enabled)return@composed" not in observer
assert "val canReveal by rememberUpdatedState(enabled)" in observer
assert observer.count(".pointerInput(horizontalBrowsing)") == 1
assert observer.index("if(!canReveal)return@awaitEachGesture") > observer.index("awaitFirstDown")
assert observer.index("if(!canReveal)break") > observer.index("while(true)")
assert "change.consume();reveal()" in observer
assert "if(canReveal)customActions" in observer
assert "if(!canReveal)false else{reveal();true}" in observer
print("Gallery metadata remains attached for one continuous contact without revealing during scroll.")
