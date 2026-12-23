"""Governed raw-evidence preparation for owned acquisition objectives.

This module contains future execution code only. Every source byte and paired
label is explicitly authorized, hash-pinned and partitioned before decoding.
It performs actual format decoding, native field projection, tokenization and
numeric label construction; it does not download data, invent annotations or
replace missing evidence with generated examples.
"""
from __future__ import annotations

from dataclasses import asdict
from fractions import Fraction
from hashlib import sha256
from io import BytesIO
from pathlib import Path
import json
import math
import os
import tempfile
import zipfile

from .contracts import AcquisitionRecord,OwnedFault,canonical,digest
from .data import validate_partitions
from .bundle import hashlib_file


REQUIRED_FIELDS={
    "codec":{"media"},"flow":{"media"},"sequence":{"tokens","targets"},
    "edit-localization":{"source","editable","editable_valid"},
    "geometry":{"tokens","targets"},"perception":{"media","masks","classes","boxes","landmarks","landmark_visibility","knownness","knownness_valid","inverse_depth","depth_valid"},
    "voice-performance":{"phones","duration","hz","voiced","effort","register","acoustic"},
    "voice-alignment":{"media","sample_lengths","phones","phone_lengths"},
    "speech-transcription":{"media","sample_lengths","tokens","targets"},
    "writing-entailment":{"statement_tokens","truth"},"creator":{"terms","targets","family","obligations","resource_prediction","parameters"},
    "native-graph":set(),
}


def pointer(value,path):
    if path=="":return value
    if not isinstance(path,str) or not path.startswith("/"):
        raise OwnedFault("invalid_evidence","Paired label selection requires an exact JSON pointer")
    for token in path[1:].split("/"):
        key=token.replace("~1","/").replace("~0","~")
        if isinstance(value,list):
            if not key.isdecimal() or key!=str(int(key)) or int(key)>=len(value):
                raise OwnedFault("invalid_evidence","Paired label index is outside the actual native value")
            value=value[int(key)]
        elif isinstance(value,dict) and key in value:value=value[key]
        else:raise OwnedFault("invalid_evidence","Paired label field is absent",pointer=path)
    return value


def _integer_array(value,dtype):
    import numpy as np
    raw=np.asarray(value)
    if raw.dtype.kind not in "biu" or raw.dtype.kind=="b" and np.dtype(dtype).kind!="b":
        raise OwnedFault("invalid_target","Discrete acquired labels require actual discrete source values")
    bounds=np.iinfo(dtype) if np.dtype(dtype).kind in "iu" else None
    if bounds is not None and raw.size and (int(raw.min())<bounds.min or int(raw.max())>bounds.max):
        raise OwnedFault("invalid_target","Acquired discrete values exceed their declared target representation")
    return raw.astype(dtype)


def _native_array(value,recipe):
    import numpy as np
    dtype=np.dtype(recipe["dtype"])
    if dtype.kind not in "biuf" or dtype.hasobject or dtype.fields is not None:
        raise OwnedFault("invalid_target","Only explicit finite numeric training arrays are admitted")
    shape=recipe["shape"]
    if not isinstance(shape,list) or any(type(size) is not int or size<0 for size in shape):
        raise OwnedFault("invalid_target","Native paired label extent requires explicit nonnegative integers")
    def check(node,axis):
        if axis==len(shape):
            if type(node) not in (int,float,bool) or type(node) is float and not math.isfinite(node):
                raise OwnedFault("invalid_target","Native paired label scalar is not finite numeric evidence")
            return
        if not isinstance(node,list) or len(node)!=shape[axis]:
            raise OwnedFault("invalid_target","Native paired label tree does not match the admitted extent")
        for item in node:check(item,axis+1)
    check(value,0)
    array=_integer_array(value,dtype) if dtype.kind in "biu" else np.asarray(value,dtype=dtype)
    if list(array.shape)!=recipe["shape"] or not np.isfinite(array).all():
        raise OwnedFault("invalid_target","Native paired label shape or numerical domain differs")
    return array


class EvidencePreparer:
    """Prepare immutable numeric examples using host-granted evidence paths.

    `sources` maps each evidence root to its exact AcquisitionRecord. Recipes
    can select those bytes and fields, never add arbitrary paths, labels,
    remote endpoints, hidden corpora or model-generated independent truth.
    """
    def __init__(self,*,sources,raw_root,prepared_root,grant,observed_time,tokenizer,budget,capabilities,limits):
        if not {"prepare_owned_evidence","write_prepared_corpus"}<=set(capabilities):
            raise OwnedFault("permission_denied","Raw preparation requires its subsequent explicit execution and destination grants")
        self.sources=dict(sources)
        for root,record in self.sources.items():
            record.validate()
            if root!=record.sha256:
                raise OwnedFault("invalid_evidence","Evidence lookup is not keyed by its actual content digest")
        validate_partitions(self.sources.values())
        self.raw_root=Path(raw_root).resolve()
        self.destination=Path(prepared_root).resolve()
        self.grant,self.observed_time,self.tokenizer,self.budget,self.limits=grant,observed_time,tokenizer,budget,dict(limits)

    def read(self,root,split):
        record=self.sources.get(root)
        if record is None or record.split!=split:
            raise OwnedFault("evidence_leakage","An example requested a source outside its frozen partition")
        if split=="sealed":
            raise OwnedFault("permission_denied","Owned training preparation cannot consume independently sealed truth")
        purpose="training" if split=="construction" else "development"
        self.grant.require(record.source,purpose,self.observed_time)
        path=(self.raw_root/record.path).resolve()
        if not path.is_relative_to(self.raw_root) or not path.is_file():
            raise OwnedFault("permission_denied","Raw evidence path leaves its granted corpus root")
        size=path.stat().st_size
        if size>self.limits["source_bytes"]:
            raise OwnedFault("resource_exhausted","Complete raw evidence exceeds the admitted preparation profile")
        self.budget.charge(work=size,reserve=size)
        try:
            raw=path.read_bytes()
            if len(raw)!=size or sha256(raw).hexdigest()!=root:
                raise OwnedFault("corrupt_evidence","Authorized raw source changed before preparation")
            return record,raw
        except BaseException:
            self.budget.release(size)
            raise

    def _json(self,raw,recipe):
        if len(raw)>self.limits["label_bytes"]:
            raise OwnedFault("resource_exhausted","Complete paired label document exceeds its bound")
        def duplicate(pairs):
            value={}
            for key,item in pairs:
                if key in value:raise OwnedFault("invalid_evidence","Duplicate native label field")
                value[key]=item
            return value
        def nonfinite(value):raise OwnedFault("invalid_evidence","Nonfinite native label number",spelling=value)
        return pointer(json.loads(raw.decode("utf-8"),object_pairs_hook=duplicate,parse_constant=nonfinite),recipe.get("pointer",""))

    def transform(self,raw,recipe,*,primary=None):
        import numpy as np
        from . import resources
        operation=recipe["operation"]
        if operation=="native-array":
            shape=recipe["shape"]
            if not isinstance(shape,list) or len(shape)>self.limits["array_rank"] or any(type(size) is not int or size<0 for size in shape):
                raise OwnedFault("invalid_target","Actual acquired numeric rank/extent is outside its grant")
            elements=math.prod(shape)
            dtype=np.dtype(recipe["dtype"])
            extent=elements*dtype.itemsize
            if extent>self.limits["prepared_bytes"]:
                raise OwnedFault("resource_exhausted","Paired label extent exceeds the admitted numeric allocation")
            self.budget.charge(work=elements,reserve=extent*3)
            return {recipe["field"]:_native_array(self._json(raw,recipe),recipe)}, {"selection":recipe.get("pointer","")}
        if operation in ("tokens","paired-sequence"):
            if recipe["source_format"]=="text":
                value=raw.decode("utf-8")
            elif recipe["source_format"]=="native-json":
                value=self._json(raw,recipe)
                if recipe.get("representation")=="native-candidate":
                    from ..knowledge_providers import encode_native_candidate
                    value=encode_native_candidate(value,self.budget,maximum_depth=recipe["maximum_native_depth"])
                from .structured import validate
                if "schema" in recipe and not validate(value,recipe["schema"]):
                    raise OwnedFault("invalid_target","Actual paired native value is outside the file-owned decoding grammar")
                value=canonical(value).decode("utf-8")
            else:raise OwnedFault("invalid_target","Unknown acquired literal source representation")
            encoded=self.tokenizer.encode(value,bos=True,eos=True)
            capacity=recipe["capacity"]
            required=len(encoded)-1 if operation=="paired-sequence" else len(encoded)
            if type(capacity) is not int or capacity<required:
                raise OwnedFault("resource_exhausted","The complete acquired literal exceeds its token profile",required=required,capacity=capacity)
            self.budget.charge(work=len(encoded),reserve=capacity*16)
            if operation=="paired-sequence":
                tokens=np.full((1,capacity),self.tokenizer.PAD,dtype=np.int64)
                targets=np.full((1,capacity),-100,dtype=np.int64)
                tokens[0,:required]=encoded[:-1]
                targets[0,:required]=encoded[1:]
                arrays={recipe.get("input_field","tokens"):tokens,recipe.get("target_field","targets"):targets}
            else:
                tokens=np.full((1,capacity),self.tokenizer.PAD,dtype=np.int64)
                tokens[0,:required]=encoded
                arrays={recipe["field"]:tokens}
            return arrays,{"tokenizer":self.tokenizer.revision,"literalSha256":sha256(value.encode("utf-8")).hexdigest(),"tokens":len(encoded),"complete":True}
        if operation=="native-fields":
            from .construction import conditioning_tensors
            native=self._json(raw,recipe)
            profile=recipe["profile"]
            result=conditioning_tensors(native,self.tokenizer,node_capacity=profile["nodes"],label_capacity=profile["label_tokens"],
                maximum_depth=profile["maximum_depth"],budget=self.budget)
            arrays={"construction_"+key:result[key] for key in ("labels","fields","adjacency","valid")}
            arrays["construction_present"]=np.asarray([native is not None],dtype=np.bool_)
            return arrays,{"nativeSha256":digest(native),"projection":result["retained"]["projection"],"sourcePreserved":True}
        if operation=="image":
            from PIL import Image
            filters={"nearest":Image.Resampling.NEAREST,"bilinear":Image.Resampling.BILINEAR,"lanczos3":Image.Resampling.LANCZOS}
            decoded=resources.image_pixels(raw,maximum_pixels=self.limits["pixels"],maximum_frames=1)
            pixels=decoded["pixels"]
            if "crop" in recipe:
                x,y,width,height=recipe["crop"]
                if any(type(value) is not int for value in (x,y,width,height)) or min(x,y)<0 or min(width,height)<=0 or x+width>pixels.shape[1] or y+height>pixels.shape[0]:
                    raise OwnedFault("invalid_target","Acquisition crop leaves the actual observed image")
                pixels=pixels[y:y+height,x:x+width]
            width,height=recipe["extent"]
            if type(width) is not int or type(height) is not int or min(width,height)<=0 or width*height>self.limits["pixels"] or recipe["filter"] not in filters:
                raise OwnedFault("invalid_target","Image acquisition transform lacks an admitted explicit filter/extent")
            self.budget.charge(work=pixels.size+width*height*64,reserve=width*height*32)
            pixels=np.asarray(Image.fromarray(pixels).resize((width,height),filters[recipe["filter"]]))
            channels=recipe["channels"]
            if channels not in (3,4):raise OwnedFault("invalid_target","Acquisition image color channels")
            pixels=pixels[:,:,:channels]
            if recipe["domain"]=="signed-unit":array=pixels.astype(np.float32)/127.5-1.
            elif recipe["domain"]=="unit":array=pixels.astype(np.float32)/255.
            elif recipe["domain"]=="byte":array=pixels.copy()
            else:raise OwnedFault("invalid_target","Image acquisition numerical domain")
            if recipe["layout"]=="NCHW":array=array.transpose(2,0,1)[None]
            elif recipe["layout"]!="HWC":raise OwnedFault("invalid_target","Explicit image acquisition layout")
            return {recipe["field"]:array},{"originalExtent":decoded["size"],"crop":recipe.get("crop"),"extent":[width,height],"filter":recipe["filter"],"originalResourcePreserved":True}
        if operation=="audio":
            from .dsp import resample
            decoded=resources.audio_samples(raw,maximum_samples=self.limits["audio_samples"])
            samples=decoded["samples"]
            start,end=recipe["sample_interval"]
            if type(start) is not int or type(end) is not int or not 0<=start<end<=len(samples):
                raise OwnedFault("invalid_target","Acquisition audio interval leaves actual source samples")
            selected=samples[start:end]
            matrix=_native_array(recipe["channel_matrix"],{"dtype":"<f8","shape":[samples.shape[1],recipe["channels"]]})
            selected=selected@matrix
            rate=recipe["sample_rate"]
            if type(rate) is not int or rate<=0:
                raise OwnedFault("invalid_target","Acquisition sample rate must be explicit")
            selected=resample(selected,decoded["sample_rate"],rate,self.budget,support=recipe["resampling_support"])
            actual=len(selected)
            maximum=recipe["maximum_samples"]
            if actual>maximum:raise OwnedFault("resource_exhausted","Complete acquired audio exceeds the admitted sample profile")
            if recipe["pad"]:
                padded=np.zeros((maximum,recipe["channels"]),dtype=np.float32)
                padded[:actual]=selected
                selected=padded
            array=selected.T[None].astype(np.float32)
            arrays={recipe["field"]:array}
            if recipe.get("length_field"):arrays[recipe["length_field"]]=np.asarray([actual],dtype=np.int64)
            return arrays,{"sourceRate":decoded["sample_rate"],"sourceInterval":[start,end],"sampleRate":rate,"actualSamples":actual,
                "channelMatrix":recipe["channel_matrix"],"duration":{"numerator":end-start,"denominator":decoded["sample_rate"]},"paddingIsMasked":recipe["pad"]}
        if operation=="video":
            schedule=None
            if "schedule_evidence" in recipe:
                if primary is None or recipe["schedule_evidence"]==primary.sha256:
                    raise OwnedFault("invalid_evidence","External video timing must be a distinct pinned paired source")
                schedule_record,schedule_raw=self.read(recipe["schedule_evidence"],primary.split)
                try:
                    if (schedule_record.source_group,schedule_record.work_group)!=(primary.source_group,primary.work_group):
                        raise OwnedFault("evidence_leakage","Ugoira clock is not grouped with its actual original work/source")
                    self.budget.charge(reserve=len(schedule_raw)*32+8192)
                    schedule=self._json(schedule_raw,{"pointer":recipe.get("schedule_pointer","")})
                finally:self.budget.release(len(schedule_raw))
            decoded=resources.video_frames(raw,maximum_pixels=self.limits["pixels"],maximum_frames=self.limits["frames"],
                budget=self.budget,schedule=schedule,maximum_metadata_bytes=self.limits["label_bytes"],
                maximum_encoded_frame_bytes=self.limits["source_bytes"])
            indices=recipe["frame_indices"]
            if not indices or any(type(index) is not int or not 0<=index<len(decoded["frames"]) for index in indices) or any(a>=d for a,d in zip(indices,indices[1:])):
                raise OwnedFault("invalid_target","Temporal acquisition must select actual ordered source frames")
            frames=np.stack([decoded["frames"][index] for index in indices]).astype(np.float32)/127.5-1.
            if list(frames.shape[1:3])!=recipe["extent"]:
                raise OwnedFault("invalid_target","Temporal acquisition requires its complete actual spatial extent")
            times=[decoded["positions"][index] for index in indices]
            arrays={recipe["field"]:frames.transpose(3,0,1,2)[None]}
            if recipe.get("time_field"):arrays[recipe["time_field"]]=np.asarray([[float(value-times[0]) for value in times]],dtype=np.float64)
            return arrays,{"frames":indices,"positions":[{"numerator":v.numerator,"denominator":v.denominator} for v in times],
                "sourceDurations":[{"numerator":decoded["durations"][i].numerator,"denominator":decoded["durations"][i].denominator} for i in indices],
                "sourceClockEvidence":recipe.get("schedule_evidence"),"originalResourcePreserved":True}
        raise OwnedFault("invalid_preparation","Unknown explicit raw evidence transform",operation=operation)

    def prepare(self,specification):
        import numpy as np
        objective=specification["objective"]
        if objective not in REQUIRED_FIELDS or specification["split"] not in ("construction","development"):
            raise OwnedFault("invalid_preparation","Actual acquisition objective/partition is unavailable")
        if not specification["recipes"]:
            raise OwnedFault("unavailable_evidence","No actual source recipes were supplied")
        arrays,receipts,records={},[],[]
        live_before=self.budget.reservations
        try:
            for recipe in specification["recipes"]:
                record,raw=self.read(recipe["evidence"],specification["split"])
                try:values,receipt=self.transform(raw,recipe,primary=record)
                finally:self.budget.release(len(raw))
                for key,value in values.items():
                    if key in arrays or not isinstance(key,str) or not key or "/" in key or "\\" in key:
                        raise OwnedFault("invalid_preparation","Prepared training field identity repeats or is not canonical")
                    if value.dtype.kind not in "biuf" or not np.isfinite(value).all():
                        raise OwnedFault("invalid_target","Prepared actual numeric target is not finite")
                    arrays[key]=value
                records.append(record)
                receipts.append({"source":asdict(record),"recipe":recipe,"operation":receipt})
                if recipe.get("operation")=="video" and "schedule_evidence" in recipe:
                    clock=self.sources[recipe["schedule_evidence"]]
                    records.append(clock)
                    receipts.append({"source":asdict(clock),"recipe":{"operation":"source-bound-video-clock",
                        "pointer":recipe.get("schedule_pointer","")},"operation":{"sourcePreserved":True,
                        "pairedOriginal":record.sha256}})
            if REQUIRED_FIELDS[objective]-arrays.keys():
                raise OwnedFault("incomplete_target","An owned acquisition objective lacks actual paired fields",missing=sorted(REQUIRED_FIELDS[objective]-arrays.keys()))
            if objective == "native-graph":
                declared=specification.get("fields")
                if not isinstance(declared,dict) or not declared or set(declared)!=set(arrays):
                    raise OwnedFault("incomplete_target","An actual acquired graph example must declare every native input/target field")
                for name,description in declared.items():
                    if list(arrays[name].shape)!=description["shape"] or arrays[name].dtype!=np.dtype(description["dtype"]):
                        raise OwnedFault("invalid_target","Prepared graph evidence differs from its frozen actual native field",field=name)
            if objective not in ("codec","speech-transcription","native-graph") and not {"brief_tokens","native"}&arrays.keys():
                raise OwnedFault("incomplete_target","Acquisition lacks its actual owned intent/native context")
            size=sum(value.nbytes for value in arrays.values())
            if size>self.limits["prepared_bytes"]:
                raise OwnedFault("resource_exhausted","Complete actual prepared example exceeds its admitted byte profile")
            self.budget.charge(work=size,reserve=size*2)
            content=BytesIO()
            with zipfile.ZipFile(content,"w",compression=zipfile.ZIP_STORED) as archive:
                for key,value in sorted(arrays.items()):
                    array_bytes=BytesIO()
                    np.lib.format.write_array(array_bytes,np.ascontiguousarray(value),allow_pickle=False)
                    entry=zipfile.ZipInfo(key+".npy",date_time=(1980,1,1,0,0,0))
                    entry.compress_type=zipfile.ZIP_STORED
                    archive.writestr(entry,array_bytes.getvalue())
            raw=content.getvalue()
            root=sha256(raw).hexdigest()
            preparation={"schema":"asterion.acquisition-preparation/1","objective":objective,"profile":specification["profile"],"specification":specification,
                "tokenizer":self.tokenizer.revision,"receipts":receipts,"preparedSha256":root,"preparedBytes":len(raw),"rightsReceipt":self.grant.receipt,
                "empiricalTruthNotInvented":True,"arrays":{key:{"shape":list(value.shape),"dtype":str(value.dtype)} for key,value in arrays.items()}}
            primary=records[0]
            lineage=sorted({record.sha256 for record in records}|{root for record in records for root in record.lineage}|
                {digest({"evidenceGroup":{"category":category,"identity":group}}) for record in records for category,group in
                    (("source",record.source_group),("identity",record.identity_group),("work",record.work_group))})
            output=AcquisitionRecord(source=primary.source,sha256=root,source_group=primary.source_group,identity_group=primary.identity_group,
                work_group=primary.work_group,split=specification["split"],rights_receipt=self.grant.receipt,modality="owned-numeric-example/1",path=root+".npz",
                lineage=tuple(lineage),epistemic=specification["epistemic"])
            output.validate()
            self.destination.mkdir(parents=True,exist_ok=True)
            self._publish(root+".npz",raw)
            self._publish(root+".preparation.json",canonical(preparation))
            return output,preparation
        finally:
            self.budget.release(max(0,self.budget.reservations-live_before))

    def _publish(self,name,raw):
        target=self.destination/name
        expected=sha256(raw).hexdigest()
        def matches():
            if target.stat().st_size!=len(raw):return False
            with target.open("rb") as stream:return hashlib_file(stream)==expected
        if target.exists():
            if not matches():
                raise OwnedFault("revision_collision","An immutable prepared artifact differs from its claimed identity")
            return
        self.budget.charge(work=len(raw),output=len(raw))
        descriptor,temp=tempfile.mkstemp(prefix=".prepared-",dir=self.destination)
        try:
            with os.fdopen(descriptor,"wb") as stream:
                stream.write(raw);stream.flush();os.fsync(stream.fileno())
            try:os.link(temp,target)
            except FileExistsError:
                if not matches():
                    raise OwnedFault("revision_collision","A concurrent prepared artifact has a different identity")
            directory=os.open(self.destination,os.O_RDONLY)
            try:os.fsync(directory)
            finally:os.close(directory)
        finally:
            try:os.unlink(temp)
            except FileNotFoundError:pass


def recipe_sources(recipes):
    """Include explicit companion source dependencies in task admission."""
    result = set()
    for recipe in recipes:
        result.add(recipe["evidence"])
        if recipe.get("operation") == "video" and "schedule_evidence" in recipe:
            companion = recipe["schedule_evidence"]
            if not isinstance(companion, str) or not companion or companion == recipe["evidence"]:
                raise OwnedFault("invalid_evidence", "Separate Ugoira clock evidence requires its actual distinct root")
            result.add(companion)
    return result


class PreparedCorpusResolver:
    """Concrete staged preparation binding for File Creator acquisition.

    The host supplies frozen recipe documents and a separately scoped evidence
    grant. A WorkItem carries only that grant's identity; it cannot broaden
    sources, destinations, split membership or execution capabilities.
    """
    def __init__(self,preparer,*,grant_identity,plans,training_capabilities,maximum_sample_bytes,graph_corpora=None):
        if not grant_identity or "train_owned_candidate" not in training_capabilities:
            raise OwnedFault("permission_denied","Owned corpus resolution requires an explicit candidate training grant")
        self.preparer,self.grant_identity=preparer,grant_identity
        self.plans=dict(plans)
        self.capabilities=frozenset(training_capabilities)
        self.maximum_sample_bytes=maximum_sample_bytes
        self.graph_corpora={} if graph_corpora is None else dict(graph_corpora)
        for root,plan in self.plans.items():
            if digest(plan)!=root:
                raise OwnedFault("stale_receipt","Frozen raw preparation plan digest differs")
        for root,corpus in self.graph_corpora.items():
            if digest(corpus)!=root or not corpus.get("plans") or len(set(corpus["plans"]))!=len(corpus["plans"]):
                raise OwnedFault("stale_receipt","Actual graph corpus is not its immutable distinct preparation plan set")

    def for_stage(self,stage,evidence_roots,grant_identity):
        from .data import Corpus
        if grant_identity!=self.grant_identity:
            raise OwnedFault("permission_denied","Acquisition task names a different host evidence authority")
        pins=stage.get("preparation_plans")
        if not pins or len(set(pins))!=len(pins):
            raise OwnedFault("unavailable_evidence","Acquisition stage lacks distinct frozen raw-evidence preparation plans")
        allowed=set(evidence_roots)
        records,receipts=[],[]
        for root in pins:
            specification=self.plans.get(root)
            if specification is None or specification["objective"]!=stage["plan"]["objective"]:
                raise OwnedFault("stale_receipt","Acquisition objective differs from its frozen raw-evidence recipe")
            used=recipe_sources(specification["recipes"])
            if not used<=allowed:
                raise OwnedFault("permission_denied","A paired raw preparation source was not authorized by this task")
            record,receipt=self.preparer.prepare(specification)
            records.append(record);receipts.append(receipt)
        if not any(record.split=="construction" for record in records):
            raise OwnedFault("unavailable_evidence","Actual prepared corpus has no authorized construction observations")
        corpus=Corpus(records,self.preparer.destination,self.preparer.grant,self.preparer.observed_time,
            max_sample_bytes=self.maximum_sample_bytes)
        corpus.preparation_receipts=tuple(receipts)
        return corpus,corpus.revision,self.capabilities

    def for_graph(self,identity,evidence_roots,grant_identity):
        """Resolve a newly owned graph's actual frozen paired evidence bank."""
        from .data import Corpus
        if grant_identity!=self.grant_identity or identity not in self.graph_corpora:
            raise OwnedFault("permission_denied","Owned graph requests an unavailable evidence authority/corpus")
        records,receipts=[],[]
        allowed=set(evidence_roots)
        for root in self.graph_corpora[identity]["plans"]:
            plan=self.plans.get(root)
            if plan is None or plan["objective"]!="native-graph" or not recipe_sources(plan["recipes"])<=allowed:
                raise OwnedFault("permission_denied","Graph acquisition source/transform was not independently admitted for this task")
            record,receipt=self.preparer.prepare(plan)
            records.append(record);receipts.append(receipt)
        if not any(record.split=="construction" for record in records):
            raise OwnedFault("unavailable_evidence","Actual graph corpus has no permitted construction partition")
        corpus=Corpus(records,self.preparer.destination,self.preparer.grant,self.preparer.observed_time,max_sample_bytes=self.maximum_sample_bytes)
        corpus.preparation_receipts=tuple(receipts)
        return corpus,corpus.revision,self.capabilities
