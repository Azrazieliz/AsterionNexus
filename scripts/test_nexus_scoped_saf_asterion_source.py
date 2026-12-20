#!/usr/bin/env python3
"""Exercise the wiring from the real scoped SAF picker to inspection, not E08 admission."""
from pathlib import Path
root = Path(__file__).resolve().parents[1]
cloud = root / 'rounder/src/main/java/com/openlocal/office/core'
provider = (cloud / 'FgTeraboxDocumentsProvider.java').read_text()
listed = provider.split('private void addDocument(MatrixCursor rows, JSONObject item,', 1)[1].split('private void addContinuation', 1)[0]
assert 'if(scope!=null)' in listed and 'scopedId(scope,cloudPath' in listed
assert 'if(!dir)docId=withExtent(docId,FgSafPackageSelection.listedExtent(' in listed
assert 'add(row, rows, DocumentsContract.Document.COLUMN_DOCUMENT_ID, docId)' in listed
opened = provider.split('public ParcelFileDescriptor openDocument(String documentId,', 1)[1]
assert opened.index('revisionForDocument(documentId,cloudPath)') < opened.index('clientForDocument(documentId)')
assert opened.index('selected.requireScope(openedScope)') < opened.index('selected.preparePackageDocument(revision,signal)')
assert opened.index('selected.preparePackageDocument(revision,signal)') < opened.index('storage.openProxyFileDescriptor(')
assert 'selected.readDocumentRange(cloudPath,position,fetch,fileSize,revision,signal)' in opened
assert 'if(!sameDocumentAccount(parentDocumentId,documentId))return false' in provider
client = (cloud / 'FgTeraboxClient.java').read_text()
refresh = client.split('void preparePackageDocument(', 1)[1].split('byte[] readDocumentRange(', 1)[0]
assert refresh.count('requireRangeAccess(signal)') == 2
assert 'liveLink(revision.path,revision,true)' in refresh
assert 'revision.requireDetails(details)' in client.split('private String liveLink(', 1)[1].split('public InputStream openRangeStream', 1)[0]
app = root / 'app/src/main/java/com/asterion/nexus'
opening = (app / 'NexusNativeDocumentSession.kt').read_text()
assert 'else if(owner==null)JSONObject().put("inspectUntrusted",true)' in opening
assert 'capabilities.optString("authority")!="Authorized"' in opening
print('Scoped SAF package rows keep their witnessed source; generic native opening still requires independent authority for computation')
