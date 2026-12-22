"""Reopen the production exact VideoFlow admission/guard SQL on real SQLite.

No TeraBox service, phone state, fixture copies of the schemas or public
media are needed. Verified receipt bytes are tested by the Nexus readback
suite; this suite tests *which* retained object may reach that code.
"""
from pathlib import Path
import re
import sqlite3
import tempfile
import unittest

from scripts.test_nexus_native_video_account_fence import APP, PUB, DB, BROWSER, SCOPE, WRONG, VIDEO_URL, sql

NEXUS = APP / 'asterion/nexus'
REG = (NEXUS / 'NexusRegistry.java').read_text()
CLOUD = (NEXUS / 'NexusCloudPublication.kt').read_text()
SAVED = (NEXUS / 'NexusSavedOriginal.kt').read_text()
OPEN = (NEXUS / 'NexusPublicationSelection.kt').read_text()
QUEUE = (APP / 'azrael/pixivdumpsync/NduCloudQueue.kt').read_text()
ENGINE = (APP / 'azrael/pixivdumpsync/NduUploadEngine.kt').read_text()
SHA = 'ab' * 32
ORIGIN = '03' * 32
OTHER = '06' * 32
URI = 'content://com.asterion.nexus.library/original/' + SHA
NAME = 'Selected film.mp4'
FOLDER = '/Videos'
ID = 57


def java_query(prefix):
    part = REG.split('"' + prefix, 1)[1]
    return ''.join(re.findall(r'"([^"\n]*)"', '"' + prefix + part.split('new String[]{', 1)[0].split('new Object[]{', 1)[0]))


def kt_query(start):
    return re.search('"""(' + re.escape(start) + '.*?)"""', PUB, re.S).group(1)


class ExactNativeOutbox(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.path = Path(self.temp.name)
        with self.open('registry') as reg:
            for table in ('originals', 'locations'):
                reg.execute(sql('CREATE TABLE ' + table, REG))
            for table in ('gallery_routes', 'adaptive_gallery_folders', 'video_selection_destinations'):
                reg.execute(sql('CREATE TABLE IF NOT EXISTS ' + table, REG))
            reg.execute('ALTER TABLE gallery_routes ADD COLUMN folder_object INTEGER')
            reg.execute("INSERT INTO originals VALUES(?,4097,'video/mp4',1)", (SHA,))
            reg.executemany("INSERT INTO locations VALUES(?,?,'downloader/video-selection',?,?,?,1)", [
                (1, SHA, SCOPE, ORIGIN, NAME), (2, SHA, SCOPE, OTHER, NAME),
                (3, SHA, WRONG, OTHER, NAME)])
        with self.open('videos') as video:
            video.execute(sql('CREATE TABLE videos', DB))
            for field in ('request', 'scope', 'destination', 'name'):
                video.execute(f'ALTER TABLE videos ADD COLUMN publication_{field} TEXT')
            for field in ('folder_id', 'location', 'checked'):
                video.execute(f'ALTER TABLE videos ADD COLUMN publication_{field} INTEGER NOT NULL DEFAULT 0')
            video.execute(sql('ALTER TABLE videos ADD COLUMN publication_browser', PUB))
            video.execute('INSERT INTO videos(id,url,title,publication_browser,publication_location) VALUES(9,?,?,?,2)',
                          (VIDEO_URL+'&legacy', NAME, BROWSER))
            video.execute(sql('ALTER TABLE videos ADD COLUMN publication_exact', PUB))
            video.execute("""INSERT INTO videos(id,url,title,state,lease,saved_uri,publication_scope,publication_name,
                                publication_location,publication_destination,publication_folder_id,publication_browser,
                                publication_request,publication_exact) VALUES(1,?,?,'publication_pending',6,?,?,?,?,?,?,?,?,1)""",
                          (VIDEO_URL, NAME, URI, SCOPE, NAME, 1, FOLDER, ID, BROWSER, 'request-a'))

    def open(self, who):
        db = sqlite3.connect(self.path / f'{who}.sqlite')
        db.execute('PRAGMA foreign_keys=ON')
        self.addCleanup(db.close)
        return db

    def pin(self, reg, location=1, scope=SCOPE, origin=ORIGIN, browser=BROWSER, path=FOLDER, folder=ID):
        return reg.execute(java_query('INSERT OR IGNORE INTO video_selection_destinations'),
                           (browser, path, folder, location, SHA, scope, origin, NAME)).rowcount

    def owner(self, db, location=1, scope=SCOPE, browser=BROWSER, path=FOLDER, folder=ID):
        return db.execute(kt_query('SELECT request_origin,state,publication_request FROM videos WHERE publication_exact=1'),
                          (URI, scope, NAME, location, path, folder, browser)).fetchall()

    def test_received_original_waits_for_exact_folder_without_creating_an_outbox_owner(self):
        pin = kt_query("id=? AND state='publication_pending' AND lease=? AND url=? AND saved_uri=?")
        with self.open('videos') as db:
            db.execute("UPDATE videos SET publication_destination=NULL,publication_folder_id=0 WHERE id=1")
            self.assertEqual(self.owner(db), [])
            key=[1,6,VIDEO_URL,URI,1,'request-a',SCOPE,BROWSER]
            update="UPDATE videos SET publication_destination=?,publication_folder_id=? WHERE "+pin
            for index,replacement in ((1,7),(2,VIDEO_URL+'&other'),(4,2),(5,'other-request'),(6,WRONG),(7,WRONG)):
                changed=key.copy(); changed[index]=replacement
                self.assertEqual(db.execute(update,(FOLDER,ID,*changed)).rowcount,0)
            self.assertEqual(db.execute(update,(FOLDER,ID,*key)).rowcount,1)
            self.assertEqual(db.execute(update,('/Wrong',ID+1,*key)).rowcount,0)
            self.assertEqual(self.owner(db), [('user','publication_pending','request-a')])

    def test_exact_pin_survives_restart_and_cannot_retarget(self):
        with self.open('registry') as reg:
            self.assertEqual(self.pin(reg, location=2), 0)
            self.assertEqual(self.pin(reg, scope=WRONG), 0)
            self.assertEqual(self.pin(reg), 1)
        with self.open('registry') as reg:
            for override in ({}, {'browser': WRONG}, {'path': '/Wrong'}, {'folder': ID+1}):
                self.assertEqual(self.pin(reg, **override), 0)
            row = reg.execute(java_query('SELECT l.origin_key,l.account_key,v.browser_scope,v.destination,v.folder_object'),
                              (1, SHA)).fetchone()
            self.assertEqual(row, (ORIGIN, SCOPE, BROWSER, FOLDER, ID))
            self.assertIsNone(reg.execute(java_query('SELECT l.origin_key,l.account_key,v.browser_scope,v.destination,v.folder_object'),
                                          (2, SHA)).fetchone())

    def test_cold_worker_has_only_one_owner_and_disappearing_selection_cannot_start(self):
        with self.open('videos') as db:
            self.assertEqual(db.execute('SELECT publication_exact,publication_location FROM videos WHERE id=9').fetchone(), (0, 2))
            self.assertEqual(self.owner(db), [('user','publication_pending','request-a')])
            for override in ({'location': 2}, {'scope': WRONG}, {'browser': WRONG}, {'path': '/Wrong'}, {'folder': ID+1}):
                self.assertEqual(self.owner(db, **override), [])
            db.execute("UPDATE videos SET state='paused' WHERE id=1")
            self.assertEqual(self.owner(db), [])
            db.execute("UPDATE videos SET state='done' WHERE id=1")
            self.assertEqual(self.owner(db), [('user','done','request-a')])
        self.assertIn('if(c.getString(1)=="done")return@use readback', PUB)
        self.assertIn('NexusOriginalStore.sourceKey(c.getString(2))!=originKey', PUB)
        with self.open('videos') as db:
            db.execute('DELETE FROM videos WHERE id=1')
            self.assertEqual(self.owner(db), [])

    def test_staging_requires_each_verified_location_and_keeps_legacy_scope(self):
        with self.open('registry') as reg:
            self.assertEqual(self.pin(reg), 1)
            self.assertEqual(self.pin(reg, 2, origin=OTHER, path='/Alternate', folder=ID+1), 1)
        with self.open('registry') as reg:
            rows = {r[0]:r[1:] for r in reg.execute(java_query('SELECT l.id,l.account_key,l.display_name,COALESCE(v.destination,r.destination)'), (SHA,))}
            self.assertEqual(rows[1], (SCOPE, NAME, FOLDER, ID, 'videos', BROWSER))
            self.assertEqual(rows[2], (SCOPE, NAME, '/Alternate', ID+1, 'videos', BROWSER))
            self.assertEqual(rows[3], (WRONG, NAME, None, None, None, None))
        staging = ENGINE.split('val approval=', 1)[1].split('if(location.sha256 in inspected',1)[0]
        self.assertIn('!queue.hasPendingPublication(uri)', staging)
        self.assertIn('legacy.all', staging)
        self.assertIn('shared.all', staging)
        self.assertIn('required.folder(),required.location()', staging)
        self.assertIn('knownCloud.matches(browser,id,path,row.size,md5)', staging)

    def test_real_callers_use_private_bytes_pinned_readback_and_matching_origin(self):
        edition = CLOUD.split('if(job.category=="videos"&&original?.sourceKind==',1)[1].split('return EditionLease(job,original){',1)[0]
        self.assertIn('registry.videoSelectionDestination(selected)==pinned',edition)
        self.assertIn('pinned.browser()==account.browserScope',edition)
        self.assertIn('pinned.folder()==job.destinationFolderId',edition)
        self.assertIn('val privateSource=phoneSource||sharedVideo', CLOUD)
        self.assertIn('if(privateSource) ::privateOriginal else null', CLOUD)
        self.assertIn('if(privateSource)checkNotNull(localPlan)', CLOUD)
        self.assertIn('retainedCopy,::stopped,::record,oneOff,::observe,edition)',ENGINE)
        self.assertIn('if(exactMedia)checkNotNull(edition?.original)',CLOUD)
        self.assertIn('edition?.videoSelectionOrigin', ENGINE)
        self.assertIn('retained!=null)', ENGINE)
        self.assertIn('pinned.browser()!=exactBrowser', SAVED)
        self.assertIn('it==pinned.browser()', OPEN)
        self.assertIn('boundBrowser(context,row,NduSettings.browserForReceipt(context,row.scope),registry)==browser', OPEN)
        scopes = QUEUE.split('internal fun publicationScopes',1)[1].split('fun hasAnyPublication',1)[0]
        self.assertIn("category NOT IN ('images','videos') OR edition_location IS NULL",scopes)
        pending = PUB.split('private fun reconcile',1)[1].split('fun repair',1)[0]
        self.assertLess(pending.index('registry.pinVideoSelectionDestination'),pending.index('queue.enqueueScoped'))
        self.assertLess(pending.index('queue.enqueueScoped'),pending.index('registry.confirmVideoObligation'))
        self.assertIn('item.locationId.takeIf{row.exact}', pending)
        self.assertIn('registry.hasVerifiedCloudLocation(', pending)


if __name__ == '__main__':
    unittest.main()
