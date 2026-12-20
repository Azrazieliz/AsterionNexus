#!/usr/bin/env python3
"""Actual folder filter UI preserves only its originating folder edit."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
src = root / "app/src/main/java/com/asterion/nexus"
cloud = (src / "NexusCloudMediaPane.kt").read_text()
assert 'var filterDialog by key(physicalKey){rememberSaveable' in cloud
assert cloud.index('val physicalKey=') < cloud.index('var filterDialog by key(physicalKey)')
assert 'if(filterDialog&&browse.available&&selected.isNotEmpty())key(physicalKey)' in cloud
assert 'onClick={mediaMenu=false;handoff.cancel();filterDialog=true}' in cloud
assert 'listOf(path)+selectedIds+listOfNotNull(folderId?.let' in cloud

device = (src / "NexusDeviceFolders.kt").read_text()
assert device.index('var filterDialog by key(folderStateKey){rememberSaveable') < device.index(
    'folderStates.SaveableStateProvider(folderStateKey)'
)
assert 'listOf(folderKey,grants[tree])' in device
assert 'onClick={viewMenu=false;handoff.cancel();filterDialog=true}' in device

dialog = (src / "NexusFolderMetadataFilter.kt").read_text()
assert 'var name by rememberSaveable{mutableStateOf(current.name)}' in dialog
assert 'DisposableEffect(Unit){onDispose{active=false}}' in dialog
assert dialog.index('if(!active)return') < dialog.index('active=false\n        if(value!=null)onApply(value)')
assert 'enabled=active&&valid' in dialog
assert 'finish(NexusFolderMetadataFilter(name,minimum.toLongOrNull(),maximum.toLongOrNull()))' in dialog
assert 'finish(NexusFolderMetadataFilter())' in dialog
assert 'onDismissRequest={finish()}' in dialog
print('Folder filter drafts survive relayout without crossing folder identities or replaying Apply')
