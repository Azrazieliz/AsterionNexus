"""Exercise the actual native-video SQLite restrictions and checked call sites."""
from contextlib import closing
from pathlib import Path
import re
import sqlite3
import tempfile
import unittest

APP = Path(__file__).resolve().parents[1] / 'app/src/main/java/com'
VIDEO = APP / 'asterion/videoflow'
DB = (VIDEO / 'VideoDb.kt').read_text()
PUB = (VIDEO / 'VideoPublication.kt').read_text()
SCOPE = '11111111-1234-4234-8234-111111111111'
BROWSER = '22222222-1234-4234-8234-222222222222'
WRONG = '33333333-1234-4234-8234-333333333333'
VIDEO_URL = 'https://publisher.invalid/exact-film.mp4?variant=main&quality=full'


def sql(fragment, source):
    return re.search(r'db.execSQL\("(' + fragment + r'[^"\n]+)"\)', source).group(1)


class NativeAccountFence(unittest.TestCase):
    def test_existing_database_upgrade_does_not_infer_current_browser_and_exact_retry_does_not_rebind(self):
        create = sql('CREATE TABLE videos', DB)
        alter = sql('ALTER TABLE videos ADD COLUMN publication_browser', PUB)
        with tempfile.TemporaryDirectory() as root:
            path = Path(root) / 'video.sqlite'
            with closing(sqlite3.connect(path)) as db, db:
                db.execute(create)
                for field in ('request', 'scope', 'destination', 'name'):
                    db.execute('ALTER TABLE videos ADD COLUMN publication_' + field + ' TEXT')
                for field in ('folder_id', 'location', 'checked'):
                    db.execute('ALTER TABLE videos ADD COLUMN publication_' + field + ' INTEGER NOT NULL DEFAULT 0')
                db.execute('INSERT INTO videos(id,url,title,publication_scope,publication_destination,publication_folder_id,publication_request) VALUES(1,?,?,?,?,57,?)',
                           (VIDEO_URL, 'Legacy original', SCOPE, '/Video', 'old-owner'))
                db.execute(alter)
                db.execute(sql('ALTER TABLE videos ADD COLUMN publication_exact', PUB))
                self.assertEqual(db.execute('SELECT publication_scope,publication_destination,publication_folder_id,publication_browser FROM videos WHERE id=1').fetchone(),
                                 (SCOPE, '/Video', 57, None))
                db.execute('INSERT INTO videos(id,url,title,state,lease,publication_scope,publication_destination,publication_folder_id,publication_request,publication_browser) VALUES(2,?,?,\'running\',18,?,?,57,?,?)',
                           (VIDEO_URL+'&source=a', 'New selection', SCOPE, '/Video', 'video-selection:owned', BROWSER))
            with closing(sqlite3.connect(path)) as restarted, restarted:
                where = re.search(r'const val RUNNING="([^"]+)"', PUB).group(1)
                retained= ('SELECT publication_request,publication_scope,publication_destination,publication_folder_id,publication_browser,publication_exact FROM videos WHERE '+where)
                self.assertEqual(restarted.execute(retained,(2,VIDEO_URL+'&source=a',18)).fetchone(),
                                 ('video-selection:owned',SCOPE,'/Video',57,BROWSER,0))
                for url,lease in [(VIDEO_URL+'&source=b',18),(VIDEO_URL+'&source=a',17)]:
                    self.assertIsNone(restarted.execute(retained,(2,url,lease)).fetchone())
                before = restarted.execute('SELECT * FROM videos WHERE id=2').fetchone()
                bound_update = re.search(r'db.execSQL\("""(UPDATE videos SET publication_request=COALESCE.*?)"""',PUB,re.S).group(1)
                self.assertEqual(restarted.execute(bound_update,('new-owner',WRONG,'/Wrong',WRONG,2)).rowcount,0)
                self.assertEqual(restarted.execute('SELECT * FROM videos WHERE id=2').fetchone(),before)

    def test_missing_folder_does_not_charge_a_publisher_failure_or_replace_partial(self):
        worker=(VIDEO / 'TransferService.kt').read_text()
        chain=worker.split('val prepared=retainingLease(db,next,attempt){VideoPublication.prepare',1)[1].split('VideoPublication.commit',1)[0]
        self.assertLess(chain.index('VideoPublication.retained'),chain.index('VideoPublication.requireFetchTarget'))
        self.assertLess(chain.index('VideoPublication.requireFetchTarget'),chain.index('downloadOne('))
        failure=worker.split('else if(t is VideoPublication.NeedsDestination)',1)[1].split('else if(t is FullVersionUnavailable)',1)[0]
        self.assertIn('holdDestination(next,reason)',failure)
        hold=DB.split('internal fun holdDestination',1)[1].split('fun hasPublishedNexusOriginal',1)[0]
        self.assertIn('id=? AND url=? AND lease=? AND state=\'running\'',hold)
        self.assertNotIn('attempts',hold)
        self.assertNotIn('retry_after',hold)
        self.assertNotIn('saved_uri',hold)

    def test_received_cloud_object_must_agree_with_the_retained_browser_and_exact_bytes(self):
        retrieve=PUB.split('fun retained(',1)[1].split('fun commit(',1)[0]
        self.assertIn('findSourceIdentity(KIND,target.scope,target.request)',retrieve)
        self.assertIn('State.CLOUD_RECEIPT',retrieve)
        self.assertIn('browserScope=target.browser',retrieve)
        publish=PUB.split('private fun reconcile',1)[1].split('fun repair',1)[0]
        self.assertIn('accepts(proof,sha,item.length)',publish)
        self.assertIn('registry.hasVerifiedCloudLocation(',publish)
        self.assertIn('NduSettings.browserForReceipt(app,scope)!=row.browser',publish)
        gate=PUB.split('fun allowed(db:VideoDb',1)[1]
        self.assertIn('if(c.getString(2)!=browser)return@use false',gate)
        self.assertIn('if(bound)boundAllowed else !found||legacyAllowed',gate)
        saved=(VIDEO / 'SavedVideoEvidence.kt').read_text()
        self.assertIn('browserScope=owner.browser',saved)
