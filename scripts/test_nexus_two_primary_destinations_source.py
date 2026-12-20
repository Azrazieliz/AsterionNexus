#!/usr/bin/env python3
"""Both mounted primary surfaces show only Home and TeraBox Library."""
import re
from pathlib import Path

root = Path(__file__).resolve().parents[1]
src = root / "app/src/main/java/com/asterion/nexus"
home = (src / "NexusHomeStart.kt").read_text()
dock = home.split("internal fun NexusHomeDock(", 1)[1].split("private fun HomeDestination(", 1)[0]
assert re.findall(r'HomeDestination\("([^"]+)"', dock) == ["Home","Library"]

shell = (src / "NexusPremiumHomeActivity.kt").read_text()
mount = shell.split("if(compactHome)NexusHomeDock(", 1)[1].split("if(fixedLibraryChrome", 1)[0]
assert 'select("Library","Folders",resume=true)' in mount
assert all(name not in mount for name in ('organising=', 'downloads=', 'astra=', 'libraryMenu='))
nav = shell.split("@Composable fun DestinationNavigation(){", 1)[1].split(
    "CompositionLocalProvider(LocalNexusChromeVisible", 1
)[0]
assert re.findall(r'NexusActionMark\("(Home|Folder)"', nav) == ["Home","Folder"]
assert 'select("Library","Home")' in nav and 'select("Library","Folders",resume=true)' in nav
assert 'SectionMenu(destination)' in nav and 'Open "+destination.lowercase()+" sections' in nav
assert 'listOf("Library" to "Folder","Organising"' not in nav
assert 'if(destination!="Library")Box{' in nav
assert 'selected=atHome' in nav and 'selected=atLibrary' in nav

more = shell.split("if(compact&&toolGroup.isEmpty())", 1)[1].split("else when(toolGroup)", 1)[0]
assert 'Text("Downloads")},onClick={done{select("Downloading","Transfers")}}' in more
assert 'Text("Core automation")},onClick={done{select("Organising","Activity")}}' in more
assert 'Text("Executables")},onClick={done{select("Astra","Executables")}}' in more
assert 'Text("Collections")},onClick={done{onRoute("Collections")}}' in shell
assert 'Text("Assemble episodes")},onClick={done{onRoute("EpisodeAssembly")}}' in shell
assert 'onReturn=::returnToPrevious' in shell and 'fun openPhoneRoot()' in shell
frames = (src / "NexusNavigationFrame.kt").read_text()
assert 'private val libraryBrowsers=setOf("Library","CoreGallery")' in frames
assert 'frame.cloud&&frame.section in libraryBrowsers' in frames
assert 'firstOrNull(::isLibraryBrowser)' in frames
print("Mounted Home and Library controls keep tools contextual and resume only TeraBox scope")
