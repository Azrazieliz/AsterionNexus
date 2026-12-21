#!/usr/bin/env python3
"""The default Home renders the real data shelves and exact native actions."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
src = root / "app/src/main/java/com/asterion/nexus"
shell = (src / "NexusPremiumHomeActivity.kt").read_text()
home = (src / "NexusLibraryHome.kt").read_text()

route = shell.split('if(compactHome||section==NEXUS_HOME_SHELVES){',1)[1].split('}else if(destination=="Astra")',1)[0]
assert 'NexusLibraryHome(' in route and 'detailed=!compactHome' in route
assert 'NexusHomeStart(' not in home and 'registry.searchDevicePage("",0,1,"All")' not in home
viewport = home.split('NexusHomeViewport(homeList,modifier,firstShelf,refresh,resumeEpoch){',1)[1]
assert 'if(!detailed)item(key="home-controls")' in viewport and 'Search Library' in viewport
assert 'onRoute("Library:Search")' in viewport and 'onClick=onAddLink' in viewport
assert 'NexusFloatingAction("Refresh","Refresh Home")' in viewport
assert 'readingRetry++;watchingRetry++;locationRevision++;suggestionEpoch++' in viewport
assert 'val localReady=refresh && (!detailed ||' in home
for visible in ('ownerLinks()', 'locationShelf()', 'recentShelves()', 'transfers()', 'key="continuing"',
                'key="native-work"', 'key="recommendations"'):
    assert visible in viewport, visible
assert 'HomeCloudMediaTile(cloud,onRead,width)' in home and 'onLocalCopy(local,NexusCopyChoice.ACTIONS)' in home
assert 'onOpen={resume(entry,video)},onDetails={continuationDetails(entry)}' in viewport
actions = home.split('fun continuationDetails(',1)[1].split('if(customization)',1)[0]
assert 'homeHandoff.prepare(tasks)' in actions
assert 'checkedContinuationFileUri(activity.applicationContext,entry)' in actions
assert 'if(canOpen(ticket))NexusFileDetails.show(activity,exact,entry.mime(),entry.name())' in actions
assert 'activeSection!="Home"&&activeSection!=NEXUS_HOME_SHELVES' in shell
print('Default Home mounts real TeraBox, position-bound history, activity and recommendations')
