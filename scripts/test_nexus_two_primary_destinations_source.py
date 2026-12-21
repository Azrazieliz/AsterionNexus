#!/usr/bin/env python3
"""Four workspace destinations; only the separate Library submenu has two entries."""
import re
from pathlib import Path

root = Path(__file__).resolve().parents[1]
src = root / "app/src/main/java/com/asterion/nexus"
home = (src / "NexusHomeStart.kt").read_text()
dock = home.split("internal fun NexusHomeDock(", 1)[1].split("private fun HomeDestination(", 1)[0]
assert re.findall(r'HomeDestination\("([^"]+)"', dock) == ["Library","Downloads","Automation","Astra"]

shell = (src / "NexusPremiumHomeActivity.kt").read_text()
mount = shell.split("if(compactHome)NexusHomeDock(", 1)[1].split("if(fixedLibraryChrome", 1)[0]
assert 'library={toggleSections("Library")}' in mount and 'libraryMenu={SectionMenu("Library")}' in mount
assert 'select("Downloading","Transfers")' in mount and 'select("Organising","Activity")' in mount
assert 'astra={toggleSections("Astra")}' in mount and 'astraMenu={SectionMenu("Astra")}' in mount
nav = shell.split("@Composable fun DestinationNavigation(){", 1)[1].split(
    "CompositionLocalProvider(LocalNexusChromeVisible", 1
)[0]
assert re.findall(r'"(Library|Downloading|Organising|Astra)" to "(?:Folder|Download|Organise|Astra)"', nav) == [
    "Library","Downloading","Organising","Astra"
]
assert 'if(active||target=="Astra")toggleSections(target)' in nav
assert 'SectionMenu(target)' in nav and '},resume=true)' in nav
assert 'showMore&&sectionMenuTarget.ifEmpty{destination}==target' in shell
choices = (src / "NexusLibraryNavigationMenu.kt").read_text()
assert 'listOf("Home","Folders")' in choices.replace(" ", "")
assert 'if(target=="Library")NexusLibraryNavigationMenu.choices else contexts.getValue(target)' in shell

more = shell.split("if(compact&&toolGroup.isEmpty())", 1)[1].split("else when(toolGroup)", 1)[0]
assert 'Text("Downloads")},onClick={done{select("Downloading","Transfers")}}' in more
assert 'Text("Core automation")},onClick={done{select("Organising","Activity")}}' in more
# A contextual Astra submenu serves all four specialists. Opening the submenu
# is not a navigation: only the chosen tool contributes a Back-stack frame.
options = shell.split("@Composable fun ViewOptions(compact:Boolean)", 1)[1].split("@Composable fun ContextActions()", 1)[0]
assert 'if(toolGroup.isEmpty())DropdownMenuItem(text={Text("Astra")},onClick={toolGroup="astra"})' in options
assert 'select("Astra","Executables")' not in options
assert '"Astra" to listOf("Art","Sound","Writer","Foundry","Executables")' in shell
assert '"astra"->contexts.getValue("Astra").forEach{choice->' in options
assert 'DropdownMenuItem(text={Text(choice)},onClick={done{select("Astra",choice)}})' in options
assert 'NexusAstraPane(section.substringAfter("Astra:")' in shell

# Exact reopen is separate from looking up the current operational edition.
# A late refresh cannot replace a revision just selected in project history.
astra = (src / "NexusAstraPane.kt").read_text()
restore = astra.split("fun useIntelligence(", 1)[1].split("LaunchedEffect(workspace,resume)", 1)[0]
assert 'if(integrated&&!exactSelection)null else prefs.getString("revision:$workspace",null)' in astra
assert 'if(exactSelection){checkedEntry=true;return@LaunchedEffect}' in restore
assert restore.index("if(exactSelection)return@LaunchedEffect") < restore.index("if(selected!=null)useIntelligence(selected)")
recents = (src / "NexusAstraRecents.kt").read_text()
assert '.putBoolean("exact:$workspace",true)' in recents.split("private fun persistSelection(", 1)[1]
surface = (src / "NexusNativeSurface.kt").read_text()
assert 'retainedState?.getString("nexus.inspectedRevision")?.let{expected->require(binding.revision==expected)}' in surface
assert 'Text("Collections")},onClick={done{onRoute("Collections")}}' in shell
assert 'Text("Assemble episodes")},onClick={done{onRoute("EpisodeAssembly")}}' in shell
assert 'onReturn=::returnToPrevious' in shell and 'fun openPhoneRoot()' in shell
frames = (src / "NexusNavigationFrame.kt").read_text()
assert 'private val libraryBrowsers=setOf("Library","CoreGallery")' in frames
assert 'frame.cloud&&frame.section in libraryBrowsers' in frames
assert 'firstOrNull(::isLibraryBrowser)' in frames
print("Four workspaces and separate Library/Astra menus use the scoped native routes")
