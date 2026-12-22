#!/usr/bin/env python3
"""A media shelf failure must not remove ordinary Device Library navigation."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
shell = (root / "app/src/main/java/com/asterion/nexus/NexusLibraryHome.kt").read_text()
empty, unavailable = shell.split('item(key="home-media-empty")', 1)[1].split('item(key="home-unavailable")', 1)
entry = 'TextButton(onClick={onRoute("Library:DeviceFolders")}){Text("Browse device files")}'
assert entry in empty and entry in unavailable
assert 'No recent media to show' not in unavailable
assert 'Some device media could not be loaded.' in unavailable
assert 'TextButton(onClick=::refreshShelves){Text("Retry")}' in unavailable
print("Home keeps explicit device browsing and retry while honestly reporting a failed shelf.")
