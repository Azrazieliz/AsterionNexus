#!/usr/bin/env python3
"""Check production selection, confirmation and durable continuation wiring."""
from pathlib import Path
src = Path(__file__).resolve().parents[1] / 'app/src/main/java/com/asterion/nexus'
ui=(src/'NexusEmbeddedDataActivity.kt').read_text()
assert 'NexusNativePreparation.review(applicationContext,s)' in ui
assert 'if(reviewSourceTicket!==ticket)return@launch' in ui
confirm=ui.split('if(chooseSource!==review||busy)return@TextButton',1)[1].split('Text("Prepare")',1)[0]
assert confirm.index('chooseSource=null') < confirm.index('NexusNativePreparation.start(applicationContext,review,policy)')
assert 'runInterruptible(Dispatchers.IO)' in confirm and 'CancellationException){throw cancelled}' in confirm
store=(src/'NexusNativePreparation.kt').read_text()
start=store.split('fun start(c:Context,review:SourceReview',1)[1].split('fun resume(c:Context',1)[0]
assert start.index('NexusLibraryInventory.preparedObservation(c,collection)') < start.index('resume(c,id)')
assert 'previous?.key?:UUID.randomUUID()' in start
assert start.index('job.put("reviewedInventoryId",previous.id)') < start.index('write(c,job)')
assert start.index('job.put("reviewedCatalogue",it.json())') < start.index('write(c,job)')
assert start.index('requireLiveConnection(c,job,expectedInventoryId=previous?.id,expectedCapture=previous?.capture)') < start.index('write(c,job)')
assert 'requireReviewActive()\n        write(c,job)\n        requireReviewActive()\n        schedule(c,id,1L)' in start
live=store.split('fun requireLiveConnection(',1)[1].split('private fun schedule',1)[0]
assert 'requireReviewedInventory(reviewed,retained?.id)' in live
assert 'requireReviewedCapture(capture,retained?.capture)' in live
assert 'requireLiveConnection(c,job)' in store.split('fun advance(c:Context,job:JSONObject',1)[1]
inv=(src/'NexusCorpusInventory.kt').read_text()
assert 'val id=prefix+fsId' in inv and 'val sourceRevision=P.digest(id+":"+bytes+":"+md5+":"+modified+":"+path)' in inv
assert '"retained-terabox-catalogue"' in inv
native=(src/'NexusNativeAcquisition.kt').read_text()
assert 'requireLiveGrant(g)' in native and 'Bind independently prepared development and sealed populations' in native
print('Preparation preserves confirmed source, capture and cancellation boundaries; construction authority remains independent')
