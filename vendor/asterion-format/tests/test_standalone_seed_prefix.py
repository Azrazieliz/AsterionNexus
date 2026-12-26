"""Actual signed original and independent native E01 corpus acquisition. Synthetic engineering fixture only."""
import os, json, hashlib, struct, tempfile, time, uuid, unittest
from pathlib import Path
from PIL import Image, ImageDraw
from asterion.native_host import NativeLibrary
from asterion.knowledge_providers import Assembly, ordinary_contract
from asterion.owned.creator import WorkItem
from asterion.owned.contracts import Budget, canonical
from asterion.owned.native_corpus import corpus_pages

class StandaloneSeedPrefix(unittest.TestCase):
    def test_signed_full_image_seed_initialization_survives_reopen(self):
        # The large full native graph is never reduced to a demo graph.
        # This fixture intentionally stops after two preparation checkpoints:
        # it proves recovery, not an actual learned or qualified image.
        self.assertIn("ASTERION_NATIVE_LIBRARY",os.environ)
        directory=tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        root=Path(directory.name)
        key=root/"fixture-key"
        key.write_bytes(bytes.fromhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"))
        pub="d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"
        ids={n:str(uuid.uuid4()) for n in ("seed","media","corpus","target")}
        trust={x:[pub] for x in ids.values()}
        limits={"work":512*2**30,"read_bytes":8*2**30,"output_bytes":(4*2**30)+(256*2**20),"memory_bytes":2*2**30,"depth":512,"branches":2_000_000}
        library=NativeLibrary(os.environ["ASTERION_NATIVE_LIBRARY"])
        def progress(*a): pass
        def digest(domain,value):
            raw=canonical(value)
            return hashlib.sha256(b"ASTERION/request/v1\0"+struct.pack("<Q",len(domain))+domain.encode()+struct.pack("<Q",len(raw))+raw).hexdigest()
        def read(session,id,kind="objects"):
            return session.request({"method":"nativeQuery","operation":"get","kind":kind,"id":id})["records"][0]
        def construct(role,a,profile,refs):
            path=root/(role+".asterion")
            p=a.object("asterion.profile","asterion:profile",{"content":{},"data":{"taxonomy":{"families":{},"terms":{},"candidates":{}}},"operations":{},"fixtureRefs":refs})
            n=a.finish()
            exp={**n["exports"],"asterion.profile":{"object":p,"contract":ordinary_contract("identification","profile",[],["native"]),"policy":{},"closureRoots":[{"table":"objects","id":p},*({"table":"objects","id":x} for x in refs)]}}
            receipt=library.construct({"construct":True,"edit":True,"path":str(path),"namespace":ids[role],"profile":profile,
                "signingKeyFile":str(key),"trustedKeys":trust,"records":n["records"],"chunks":n["chunks"],"exports":exp,
                "ownedRoots":n["ownedRoots"],"evidenceRoots":[],"validationReceipts":[]})
            return path,receipt["revision"]
        def assembly(role):
            return Assembly(WorkItem("fixture-"+role,"K07","original",None,(),ids[role],"fixture-only",("independent-engineering",),{"export_policy":{}},19),
                Budget(2**30,100_000_000_000,256*2**20),ids[role])
        def acquire_pin(role,revision,obj):return {"namespace":ids[role],"revision":revision,"object":obj}
        def attach(receiver,role,path,revision,objects):
            lease={"id":role+"-fixture-exact-acquisition","namespace":ids[role],"revision":revision,"caller":ids["seed"],
              "purpose":"synthetic original corpus training fixture","operations":["query"],"selectors":[{"object":x,"path":""} for x in objects],
              "effects":[],"not_before":10,"expires":4102444800,"cost":2**50,"retention":["local","export"],"delegate":False,"epoch":0,"parent":None,"issuer":ids[role]}
            with library.open(path,trustedKeys=trust,edit=True,signingKeyFile=str(key),observedTime=10,budget=limits) as owner:
                offer=owner.request({"method":"clipIssue","caller":ids["seed"],"lease":lease})
            result=receiver.request({"method":"clipAttach","namespace":ids[role],"revision":revision,"manifestChunk":offer["manifestChunk"],
              "policy":{"title":role,"purpose":lease["purpose"],"activeLease":lease["id"],"leases":[{"lease":offer["lease"],"proof":offer["proof"]}],"bindings":{}}})
            progress("attached",role,result.keys())
            # Router uses active clip lease for exact pinned query.
            return result
        seed=root/"seed.asterion"
        receipt=library.stage_candidate({"construct":True,"edit":True,"namespace":ids["seed"],"profile":"E01",
         "standaloneImageTrainingSeed":True,"authorityEpoch":1,"maximumCandidateBytes":64*2**20,"budget":{**limits,"output_bytes":64*2**20},
         "trustedKeys":trust,"signingKeyFile":str(key),"path":str(root/"unused.asterion"),"stagingPath":str(seed)})
        revision=receipt["revision"]
        with library.open(seed,trustedKeys=trust,compute=True,edit=True,signingKeyFile=str(key),budget=limits) as session:
            manifest=session.request({"method":"nativeQuery","operation":"manifestMetadata","namespace":ids["seed"],"revision":revision})
            exports=manifest["exports"]
            data=read(session,exports["asterion.profile"]["object"])["payload"]["data"]
            arch=next(iter(data["artworkCorpusTrainingProfiles"]))
            desc=data["artworkCorpusTrainingProfiles"][arch]
            prep=desc["preparations"]["artwork-texture"]
            metaop=desc["metadataPreparation"]
            acquisition=read(session,data["nativeAcquisitionOperations"]["asterion.acquire.architecture"]["program"])["payload"]
            alimits=desc["imageProfile"]["architectureLimits"]
            opt=acquisition["policy"]["optimizer"]
            progress("seed",revision,arch,prep,metaop,desc["sourceExtent"])
        original=root/"original.png"
        image=Image.new("RGBA",(768,544),(25,65,112,255))
        d=ImageDraw.Draw(image);d.ellipse((118,70,445,398),fill=(234,166,45,255),outline=(16,25,48,255),width=7)
        d.polygon([(450,47),(700,400),(500,495)],fill=(44,186,153,255))
        image.save(original)
        raw=original.read_bytes();sha=hashlib.sha256(raw).hexdigest()
        a=assembly("media")
        resource=a.object("original","native:resource",{"mime":"image/png","size":len(raw),"sha256":sha,"chunks":[a.bytes(raw)],"filename":original.name})
        meta=a.object("metadata","acquisition:source-metadata",{"schema":"asterion.nexus-source-metadata/1","epistemic":"observed","claimsCanonicalTruth":False,
         "source":{"contract":"asterion.nexus-corpus/1","originalSha256":sha,"metadataRevision":hashlib.sha256(b"fixture metadata").hexdigest()}})
        media,mrev=construct("media",a,"K07",[resource,meta])
        with library.open(media,trustedKeys=trust,compute=True,budget=limits) as session:
            record=read(session,meta)
        preps=[{"operation":prep,"source":"original","selection":{"window":0,"artworkScale":"mixed","artworkVisitSeed":0x123456789abc,
         "artworkVisitSchedule":"per-corpus-epoch","textureScale":2},"fields":{"media":"/media","media_extent_valid":"/valid","texture_source":"/textureSource","texture_residual":"/textureResidual","texture_valid":"/textureValid"}},
         {"operation":metaop,"source":"metadata","selection":{},"fields":{"artwork_metadata":"/native"}}]
        row={"partition":"construction","rightsReceipt":"fixture-owned","groups":["synthetic-analytic-original"],"canonicalAssetId":"synthetic:"+sha,
         "ownerCorrections":{},"sources":{"original":{"kind":"original-media","resource":acquire_pin("media",mrev,resource),"sha256":sha,"bytes":len(raw),"mime":"image/png","canonicalAssetId":"synthetic:"+sha,"provenance":{"kind":"locally-authored-test-fixture"}},
         "metadata":{"kind":"native-record","resource":acquire_pin("media",mrev,meta),"digest":digest("native-acquisition-native-record",record)}},"preparations":preps}
        a=assembly("corpus")
        corpusid=a.identity("corpus")
        pages=list(corpus_pages(ids["corpus"],corpusid,[row],count=1,page_size=1,mint_identity=lambda:a.identity("page")))
        for rec in pages:a.records["objects"][rec["id"]]=rec
        corpus,crev=construct("corpus",a,"K07",[r["id"] for r in pages])
        with library.open(corpus,trustedKeys=trust,compute=True,budget=limits) as session:
            index=session.request({"method":"nativeQuery","operation":"acquisitionCorpus","namespace":ids["corpus"],"revision":crev,"id":corpusid,"mode":"info"})
        progress("actual signed corpus",index)
        # Use the actual signed architecture role names rather than guessed model labels.
        progress("profile",desc.keys(),desc.get("stages"),opt)
        rate=opt["learningRate"];decay=opt["weightDecay"];clip=opt["gradientClip"]
        # The exact application schedule names:
        stages=["codec","image-flow","analytic-drawing","native-conditioning","edit-localization"]
        journal=root/"journal";journal.mkdir(exist_ok=True)
        grant={"executionAuthorized":True,"acquisitionAuthorized":True,"constructionGrant":True,"corpora":{"artwork":{"kind":"native","rightsReceipt":"fixture-owned","purposes":["train_owned_candidate"],"notBefore":1,"expires":4102444800,
         "resource":acquire_pin("corpus",crev,corpusid),"count":1,"indexDigest":index["indexDigest"]}},"protectedGroups":[],
         "graphAcquisition":{"architectureLimits":alimits,"devices":["native"],"maximumSteps":20,"maximumSampleBytes":512*2**20,"maximumStages":len(stages),"maximumScheduleWeight":len(stages),"learningRateRange":[rate,rate],"weightDecayRange":[decay,decay],"gradientClipRange":[clip,clip]},
         "derivatives":["E01"],"resourceCapabilities":{},"maximumStateBytes":64*2**20,"maximumJournalBytes":4*2**30,"journal":str(journal),"acquisitionRollbackGenerations":2}
        goals={"schema":"asterion.e01-native-corpus-objective/1","corpora":{x:"artwork" for x in stages},"stageWeights":{x:1 for x in stages},"allowUnlabeled":True,
         "selfSupervision":{"schema":"asterion.e01-same-original-interventions/1","regions":True,"contours":True},"steps":20,"numericalSeed":0x123456789abc,"stepsPerCheckpoint":1,
         "learningRate":rate,"weightDecay":decay,"gradientClip":clip,"maximumSampleBytes":512*2**20,"device":"native"}
        contract=ordinary_contract("e01","profile",[],["native"])
        req={"derivative":"E01","namespace":ids["target"],"identity":"Artwork","mode":"original",
         "architectureOperation":arch,"constructionOperation":arch.replace("construct/architecture","construct/file").removesuffix("/artwork-corpus"),"acquisitionOperation":"asterion.acquire.architecture",
         "architectureObjective":{"goals":goals,"constraints":{}},"constructionObjective":{"namespace":ids["target"],"identity":"Artwork","profile_contract":contract,"export_policy":exports["asterion.profile"]["policy"],"goals":{"profile":"E01"},"constraints":{},"nativeInputs":{}},
         "seed":0x123456789abc,"evidence":[{"corpus":"artwork","ordinal":0}]}
        runtime={"journal":str(root/"tasks.sqlite"),"worker":"fixture","resources":{k:limits[k] for k in ("work","memory_bytes","read_bytes","output_bytes")}|{"wall_nanos":3600*10**9,"cpu_nanos":3600*10**9},"acquisition":grant,"retainedAcquisitionWriteBytes":4*2**30}
        def opening():
            return library.open(seed,trustedKeys=trust,compute=True,edit=True,signingKeyFile=str(key),budget=limits,observedTime=10,
                taskRuntime=runtime,dependencies=[{"path":str(media),"revision":mrev},{"path":str(corpus),"revision":crev}])
        def attach_sources(session):
            attach(session,"media",media,mrev,[resource,meta]);attach(session,"corpus",corpus,crev,[r["id"] for r in pages])
        def run(session,op,**extra):return session.request({"method":"nativeAcquisition","operation":op,"job":"artwork-native-fixture",**extra})
        with opening() as session:
            attach_sources(session)
            self.assertEqual(run(session,"start",request=req)["phase"],"proposal")
            self.assertEqual(run(session,"advance")["phase"],"acquisition")
            first=run(session,"advance")
            prefix=first["seedInitialization"]
            self.assertGreater(prefix["initialized"],0)
            self.assertLess(prefix["initialized"],prefix["total"])
            self.assertEqual(prefix["optimizerStep"],0)
            self.assertIsNone(first["progress"])
            self.assertFalse(first["candidateReady"] or first["qualityVerified"])
        with opening() as session:
            attach_sources(session)
            reopened=run(session,"inspect")
            self.assertEqual(reopened["seedInitialization"],prefix)
            second=run(session,"advance")
            self.assertGreater(second["seedInitialization"]["initialized"],prefix["initialized"])
            self.assertEqual(second["seedInitialization"]["optimizerStep"],0)
            self.assertIsNone(second["progress"])
            self.assertFalse(second["candidateReady"] or second["qualityVerified"])
        self.assertEqual(hashlib.sha256(original.read_bytes()).hexdigest(),sha)
