#!/usr/bin/env python3
"""Retired collection routes return to the real Library, without a content mutation."""
from pathlib import Path
root = Path(__file__).resolve().parents[1]
src = root / "app/src/main/java/com/asterion/nexus"
nav = (src / "NexusNavigationFrame.kt").read_text()
home = (src / "NexusPremiumHomeActivity.kt").read_text()
workspace = (src / "NexusUnifiedWorkspace.kt").read_text()
core = (root / "fusion/src/main/java/com/ailm/android/ui/screens/NexusCorePane.kt").read_text()
assert 'section=="Collections"||section=="Core:Collections"' in nav
assert 'val route=activeSection(requestedRoute)' in nav
assert 'withoutRetiredCollection()' in nav
assert 'val target=frame.withoutRetiredCollection()' in home
assert 'activeSection=NexusNavigationFrame.activeSection(restoredSection)' in home
assert '"Collections","Core:Collections"->LaunchedEffect(section){onCoreRoute("ReturnLibrary")}' in workspace
assert 'AppDestination.Collections->onRoute("ReturnLibrary")' in core
assert '"Preference suggestions"->AppDestination.Collections' in core
assert not (src / "NexusCollectionsPane.kt").exists()
assert not any("NexusCollectionActions" in f.read_text() for f in src.glob("*.kt"))
print("Legacy Collections routes retired; ordinary Library and preference suggestions retained")
