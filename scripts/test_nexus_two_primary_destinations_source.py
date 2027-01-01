#!/usr/bin/env python3
"""Current four-glyph navigation, exact destination restoration and native revision custody.

The historical script name is retained for existing invocations. Its separate
Home/Folder submenus, aggregate Download board and Collections expectations
were explicitly superseded by the owner's four-system UI.
"""
import re
from pathlib import Path

root = Path(__file__).resolve().parents[1]
src = root / "app/src/main/java/com/asterion/nexus"
shell = (src / "NexusPremiumHomeActivity.kt").read_text()
choices = (src / "NexusLibraryNavigationMenu.kt").read_text()
assert re.search(r'listOf\("Gallery",\s*"Automation",\s*"Astra",\s*"Download"\)', choices)
navigation = shell.split("@Composable fun DestinationNavigation(){", 1)[1].split(
    "val setContextualChrome:", 1
)[0]
assert 'destinations.zip(listOf("Gallery","Automation","Astra","Download"))' in navigation
assert 'else if(!active)switchTo(target)' in navigation
assert 'if(active&&target=="Astra")requestAstraChooser()' in navigation
assert "NexusActionMark(mark" in navigation
assert "NexusHomeDock(" not in shell
switch = shell.split("fun switchTo(target:String)", 1)[1].split("@Composable fun DestinationNavigation", 1)[0]
assert 'showMore=false;showTools=false;toolGroup=""' in switch
assert '"Library"->"Gallery"' in switch and 'resume=true' in switch
restore = shell.split("private fun switchDestination(fallback:String)", 1)[1].split("private fun changeStorage", 1)[0]
assert "NexusNavigationFrame.primaryLibrary(" in restore
assert "NexusNavigationFrame.resumeDestination(requested,saved)" in restore
assert restore.index("rememberDestinationTrail(current)") < restore.index("loadDestinationTrail(target)") < restore.index("restore(target)")
assert "visible=immersiveChrome&&!searchSession&&chromeVisible&&!contextualChrome&&!gallerySettings" in shell
assert "WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom+WindowInsetsSides.Horizontal)" in shell

# Exact native reopened project/edition, not a new active-edition lookup.
astra = (src / "NexusAstraPane.kt").read_text()
assert 'NexusEmbeddedNativeWorkspace(Uri.parse(uri),role,revision,' in astra
assert 'inspection.optString("profile")==role&&inspection.optString("revision")==revision' in astra
assert 'The saved native revision is unavailable. No different revision was opened.' in astra
assert 'NexusIntegratedExecutables.current(' in astra  # explicit inspect current is separate
recents = (src / "NexusAstraRecents.kt").read_text()
assert '.putBoolean("exact:$workspace",true)' in recents.split("private fun persistSelection(", 1)[1]
surface = (src / "NexusNativeSurface.kt").read_text()
assert 'retainedState?.getString("nexus.inspectedRevision")?.let{expected->require(binding.revision==expected)}' in surface
assert 'NexusAstraPane(section.substringAfter("Astra:")' in shell
frames = (src / "NexusNavigationFrame.kt").read_text()
assert 'private val libraryBrowsers=setOf("Library","CoreGallery")' in frames
assert 'frame.cloud&&frame.section in libraryBrowsers' in frames
assert 'firstOrNull(::isLibraryBrowser)' in frames
assert 'retiredGalleryRoute(section)' in frames and '"Home","Library:Series"' in frames
assert 'onReturn=::returnToPrevious' in shell
assert 'rememberDestinationTrail(current)' in shell
# The new activity-owned long trail is saved outside the Binder bundle, not
# substituted by navigation from another task.
assert 'trailStore.write(trailSlot,trail)' in shell and 'trailStore.read(trailSlot,it)' in shell
assert 'frames.takeLast(40)' not in frames
print("Four direct glyphs, independent state, immersive insets and exact native revision are retained")
