"""Offline exact SQL + source-call-site fixtures (no service, network or account)."""
from pathlib import Path
import re
import sqlite3
import tempfile
import unittest
from scripts.test_nexus_shared_staging_release import A, B, SHA, URI, MD5, REGISTRY_SQL, NDU_DDL, VIDEO_DESTINATION_DDL

ROOT = Path(__file__).resolve().parents[1] / 'app/src/main/java/com'
APP = ROOT / 'asterion/nexus'
GALLERY = ROOT / 'azrael/galleryflow'
PIXIV = ROOT / 'azrael/pixivdumpsync'
REG = (APP / 'NexusRegistry.java').read_text()
QUEUE = (PIXIV / 'NduCloudQueue.kt').read_text()


class AdaptiveSelectedCustody(unittest.TestCase):
    def test_exact_reservation_is_first_writer_and_cold_read_independent_of_ui(self):
        member = REG.split('public GalleryRoute reserveAdaptiveGalleryMember', 1)[1]
        statement = re.search(r'"(INSERT OR IGNORE INTO gallery_routes.*?)"', member).group(1)
        lookup = re.search(r'db.rawQuery\("(SELECT origin_key,category,account_scope,destination,folder_object.*?)",', member).group(1)
        with tempfile.TemporaryDirectory() as root:
            path = Path(root) / 'registry.sqlite'
            with sqlite3.connect(path) as db:
                db.execute('CREATE TABLE gallery_routes(origin_key TEXT PRIMARY KEY,category,account_scope,destination,folder_object)')
                db.execute(statement, ('page-a', 'images', A, '/Owner/Art', 57))
                db.execute('INSERT INTO gallery_routes VALUES(?,?,?,?,?)', ('legacy', 'images', A, '/Old', None))
            with sqlite3.connect(path) as db:
                db.execute(statement, ('page-a', 'videos', B, '/Foreign', 99))
                db.execute(statement, ('legacy', 'images', A, '/Owner/Art', 57))
                db.execute(statement, ('page-b', 'images', A, '/Owner/Art', 57))
                db.execute(statement, ('movie-a', 'videos', A, '/Owner/Video', 58))
                self.assertEqual(db.execute(lookup, ('page-a',)).fetchone(), ('page-a', 'images', A, '/Owner/Art', 57))
                self.assertEqual(db.execute(lookup, ('page-b',)).fetchone(), ('page-b', 'images', A, '/Owner/Art', 57))
                self.assertEqual(db.execute(lookup, ('movie-a',)).fetchone(), ('movie-a', 'videos', A, '/Owner/Video', 58))
                self.assertEqual(db.execute(lookup, ('legacy',)).fetchone(), ('legacy', 'images', A, '/Old', None))

    def test_real_cleanup_projection_keeps_exact_kind_location_and_independent_legacy(self):
        with sqlite3.connect(':memory:') as db:
            db.execute(VIDEO_DESTINATION_DDL)
            db.executescript('''CREATE TABLE locations(id,sha256,display_name,source_kind,account_key,origin_key);
                CREATE TABLE gallery_routes(origin_key,account_scope,category,destination,folder_object);
                CREATE TABLE adaptive_gallery_folders(origin_key,browser_scope);''')
            db.executemany('INSERT INTO locations VALUES(?,?,?,?,?,?)', [
                (1,SHA,'art.webp','downloader/images',A,'selected-image'),
                (2,SHA,'movie.webm','downloader/videos',A,'selected-video'),
                (3,SHA,'art.webp','downloader/images',A,'legacy'),
                (4,SHA,'art.webp','downloader/images',B,'selected-image'),
            ])
            db.executemany('INSERT INTO gallery_routes VALUES(?,?,?,?,?)', [
                ('selected-image',A,'images','/Owner/Art',57),
                ('selected-video',A,'videos','/Owner/Video',58),
            ])
            db.executemany('INSERT INTO adaptive_gallery_folders VALUES(?,?)', [
                ('selected-image','browser-a'),('selected-video','browser-a'),
            ])
            self.assertEqual(db.execute(REGISTRY_SQL, (SHA,)).fetchall(), [
                (1,A,'art.webp','/Owner/Art',57,'images','browser-a'),
                (2,A,'movie.webm','/Owner/Video',58,'videos','browser-a'),
                (3,A,'art.webp',None,None,None,None),
                (4,B,'art.webp',None,None,None,None),
            ])

    def test_exact_path_object_location_must_all_match_same_account(self):
        self.assertIn('if(folderId==null||sharedVideoLocation!=null)', QUEUE)
        self.assertIn('sharedVideoLocation!=null->" AND destination_folder_id=? AND destination_folder=?"', QUEUE)
        self.assertIn('sharedVideoLocation?.let{add("edition_location" to it.toString())}', QUEUE)
        cloud = (APP / 'NexusCloudPublication.kt').read_text()
        self.assertIn('val plan=if(privateSource)checkNotNull(localPlan)', cloud)
        self.assertIn('route.destination==job.destination&&route.folderObject!=null&&route.folderObject==job.destinationFolderId', cloud)
        self.assertIn('route?.folderObject?.let{owner.item()?.locationId}', (GALLERY / 'GallerySavedOriginal.kt').read_text())

    def test_results_commit_existing_ledger_before_service_and_restore_only_bound_snapshot(self):
        actions = (PIXIV / 'AdaptiveProviderActions.kt').read_text().split('private fun request(', 1)[1]
        self.assertLess(actions.index('AdaptiveSelectedDestination.capture(context,category)'), actions.index('rememberBound(context'))
        self.assertLess(actions.index('rememberBound(context'), actions.index('context.startForegroundService('))
        service = (GALLERY / 'SyncForegroundService.kt').read_text()
        self.assertIn('GalleryRequestLedger.selected(this,candidate)', service)
        self.assertIn('job.boundSelection&&job.destination==null', service)
        self.assertIn('selectedDestination=job.destination', service)
        engine = (GALLERY / 'SyncEngine.kt').read_text()
        self.assertLess(engine.index('selectedDestination.requireFolder(context)'), engine.index('runExactAlbum(db,selectedFiles'))
        self.assertIn('!files.matchesSelectedDestination(media)', engine)
        self.assertIn('it.boundSelection&&it.siteSource==ref.source.wireName', engine)

    def test_exact_reconnect_only_renews_and_explicit_retry_rejoins_original(self):
        browser = (APP / 'NexusBrowseSession.kt').read_text()
        sheet = browser.split('internal fun showGalleryAccountAccess', 1)[1].split('private class ChangedPublication', 1)[0]
        self.assertIn('accountHoldCurrent(app,shown)', sheet)
        self.assertIn('NduSettings.browserForReceipt(app,pin.upload)!=pin.browser', sheet)
        self.assertIn('it.scope==pin.browser', sheet)
        target, callback = sheet.split('},retry={', 1)
        self.assertNotIn('retryAccountHold', target)
        self.assertIn('GalleryRequestLedger.retryAccountHold(app,shown)', callback.split('})',1)[0])
        shared = browser.split('fun showSavedDownloadAccountAccess(',1)[1]
        renew, retry = shared.split('TextButton(enabled=!retrying,onClick={\n                                retrying=true', 1)
        self.assertIn('BrowseReconnect(account', renew)
        self.assertNotIn('retry()', renew)
        self.assertIn('target();retry()', retry)
        svc = (GALLERY / 'SyncForegroundService.kt').read_text()
        self.assertIn('GalleryRequestLedger.ready(this)', svc)
        self.assertIn('result.selectedAccountHeld', svc)
        self.assertIn('gallery-account:', (PIXIV / 'UnifiedDownloadsUi.kt').read_text())
