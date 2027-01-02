#!/usr/bin/env python3
"""Source wiring regression: actual pure range policy exercised in JVM separately."""
from pathlib import Path
import unittest
ROOT=Path(__file__).resolve().parents[1]
WEB=(ROOT/'app/src/main/java/com/asterion/nexus/NexusDownloadV11Web.kt').read_text()
TRANSPORT=(ROOT/'app/src/main/java/com/azrael/galleryflow/AdaptiveProviderTransport.kt').read_text()
RETRIEVE=WEB.split('override fun retrieve(context:Context,source:Source,work:Work,member:Member',1)[1].split('internal data class Segment',1)[0]
class Recovery(unittest.TestCase):
    def test_same_whole_prefix_is_rehashed_before_new_locator_receipt(self):
        part=RETRIEVE.split('val retainedPin=',1)[1].split('var pin=retainedPin',1)[0]
        self.assertIn('row.optString("schema")=="nexus-v11-range/2"&&exactWholeSha!=null&&recordedDigest==exactWholeSha',part)
        self.assertLess(part.index('hashPrefix(part,pinned.offset,stop)'),part.index('writePin(pinned,row.getString("sha256"))'))
        self.assertIn('if((check?:hex(state.digest()))!=row.optString("sha256"))null',part)
        self.assertIn('Publisher source digest mismatch',RETRIEVE)
    def test_refresh_is_exact_and_route_is_not_rewritten(self):
        self.assertIn('if(e.code in setOf(404,410)&&renewLocator())',RETRIEVE)
        self.assertNotIn('403,',RETRIEVE.split('var receivedSha',1)[1].split('val window=',1)[0])
        self.assertIn('validateProbe(next)',RETRIEVE)
        self.assertIn('rebindVerifiedExact(p,address,exactWholeSha,expected,media.observedTag)',RETRIEVE)
        self.assertIn('binding.requireSameRoute(current.toString())',TRANSPORT)
        self.assertIn('GalleryV11RangePolicy.atTarget(v11Resume,current.toString())',TRANSPORT)
        self.assertIn('effectiveAddress=initial.address',TRANSPORT)
    def test_complete_transient_custody_is_not_a_manifest_or_browser_shortcut(self):
        self.assertIn('member.method=="web-refresh"&&details.optBoolean("refreshLocator")',RETRIEVE)
        self.assertIn('opt(details,"sourcePage")==member.url&&AdaptiveProviderUrl.samePublisher(source.url,member.url)',RETRIEVE)
        self.assertLess(RETRIEVE.index('hash(complete,stop)==declaredSha'),RETRIEVE.index('val selectedLocator=currentLocator'))
if __name__=='__main__':unittest.main()
