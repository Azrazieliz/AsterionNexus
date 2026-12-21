#!/usr/bin/env python3
"""Verify the existing Home/Library popup lifetimes at their actual composition sites."""
from pathlib import Path

source = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
home = (source / "NexusPremiumHomeActivity.kt").read_text()
menu = (source / "NexusAnchoredMenu.kt").read_text()
choices = (source / "NexusLibraryNavigationMenu.kt").read_text()

begin = home.index("val workspaceStates=rememberSaveableStateHolder()")
end = home.index("var chromeVisible",begin)
state = home[begin:end]
assert "key(section,cloudAccountScope,category)" in state
assert state.count("rememberSaveable") == 5  # holder plus four scoped menu values
assert "var showMore by sectionsOpen" in state
assert "var showTools by viewOptionsOpen" in state
assert "var toolGroup by viewOptionsPage" in state
assert "var sectionMenuTarget by key(section,cloudAccountScope,category)" in state
assert "LaunchedEffect(section){requestChrome()}" in home
assert 'if(showSearch){showMore=false;showTools=false;toolGroup="";requestChrome()}' in home
assert 'NexusAnchoredMenu(expanded=showTools,onDismissRequest={showTools=false;toolGroup=""}' in home
assert 'title=if(toolGroup=="astra")"Astra" else "Current view options",page=toolGroup' in home

# Section choices mount in the same constrained popup, not the obsolete
# Material dropdown. Back/outside dismissal or a choice closes that popup.
sections = home.split("@Composable fun SectionMenu(target:String)", 1)[1].split("@Composable fun DestinationNavigation()", 1)[0]
assert "val expanded=showMore&&sectionMenuTarget.ifEmpty{destination}==target" in sections
assert 'NexusAnchoredMenu(expanded=expanded,onDismissRequest={showMore=false},title="${workspaceLabel(target)} sections")' in sections
assert "if(target==\"Library\")NexusLibraryNavigationMenu.choices else contexts.getValue(target)" in sections
assert sections.index("onClick={showMore=false;select(target,choice") > sections.index("DropdownMenuItem(")

start = menu.index("internal fun NexusAnchoredMenu(")
popup = menu[start:]
assert popup.index("if (!expanded) return") < popup.index("key(page) { rememberScrollState() }")
assert popup.index("key(page) { rememberScrollState() }") < popup.index("val visible = bounds ?: return")
assert ".verticalScroll(scroll)" in popup
assert "dismissOnBackPress = true, dismissOnClickOutside = true" in popup
assert 'listOf("Home","Folders")' in choices.replace(" ","")
print("Scoped Home/Library contextual menus retain their page and scroll across window relayout")
