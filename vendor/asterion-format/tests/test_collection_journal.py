"""Future source regressions for E09's durable bounded collection path.

No corpus, model, media or product artifact is prepared by this source. These
cases run only in a separately authorized test phase.
"""
from dataclasses import asdict

import pytest

from asterion.owned.collection_resources import CollectionResources
from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.creator import CollectionJobs, WorkItem
from asterion.owned.native_backend import _native_grant


def entry(number):
    return {"identity":f"CH{number:06}","revision":str(number),"object":f"native-object-{number}"}


def work(source):
    return WorkItem(source["identity"],"K01","reconstruction",None,("authorized-evidence",),
        "target-owner","construction-grant",("profile_valid",),{"source":source},7)


def page(entries,*,next_cursor=None,count=None):
    return {"revision":"pinned","canonical_order":True,"entries":entries,
        "next_cursor":next_cursor,"complete":next_cursor is None,"count":len(entries) if count is None else count}


def resources(path,*,budget=None,cancelled=lambda:False):
    return CollectionResources(budget or Budget(128<<20,100_000_000,16<<20),path,
        maximum_record=1<<20,maximum_journal=64<<20,maximum_entries=50000,cancelled=cancelled)


def test_interrupted_page_reuses_immutable_staged_rows_before_cursor_advance(tmp_path):
    jobs=CollectionJobs(tmp_path/"queue.sqlite")
    calls=[]
    def prepare(source):
        calls.append(source["identity"])
        if len(calls)==2:raise OwnedFault("resumable_pause","future injected interruption")
        return work(source)
    with pytest.raises(OwnedFault) as interrupted:
        jobs.enumerate("taxonomy","pinned",lambda *_:page([entry(1),entry(2)]),prepare)
    assert interrupted.value.code=="resumable_pause"
    assert len(jobs.entries())==1
    jobs.enumerate("taxonomy","pinned",lambda *_:page([entry(1),entry(2)]),work)
    assert len(jobs.entries())==2
    with jobs._connect() as db:
        cursor=db.execute("SELECT complete,entries FROM collection_cursors").fetchone()
        assert tuple(cursor)==(1,2)
        assert db.execute("SELECT COUNT(*) FROM collection_pages").fetchone()[0]==1


def test_concurrent_enumerator_cannot_rewind_a_completed_cursor(tmp_path):
    first=CollectionJobs(tmp_path/"queue.sqlite")
    second=CollectionJobs(tmp_path/"queue.sqlite")
    actual=page([entry(1)])
    def interleaved(*_):
        second.enumerate("taxonomy","pinned",lambda *_:actual,work)
        return actual
    with pytest.raises(OwnedFault) as conflict:
        first.enumerate("taxonomy","pinned",interleaved,work)
    assert conflict.value.code=="resumable_pause"
    with first._connect() as db:
        row=db.execute("SELECT complete,entries FROM collection_cursors").fetchone()
        assert tuple(row)==(1,1)


def test_repeated_identity_cannot_satisfy_collection_count(tmp_path):
    jobs=CollectionJobs(tmp_path/"queue.sqlite")
    def query(_taxonomy,_revision,cursor,_limit):
        return page([entry(1)],next_cursor="second" if cursor is None else None,count=2)
    with pytest.raises(OwnedFault) as repeated:
        jobs.enumerate("taxonomy","pinned",query,work,page_size=1)
    assert repeated.value.code=="invalid_query"
    with jobs._connect() as db:
        assert db.execute("SELECT complete FROM collection_cursors").fetchone()[0]==0


def test_opaque_cursor_cycle_is_detected_across_process_restarts(tmp_path):
    jobs=CollectionJobs(tmp_path/"queue.sqlite")
    pages={None:page([entry(1)],next_cursor="a",count=4),
        "a":page([entry(2)],next_cursor="b",count=4),
        "b":page([entry(3)],next_cursor="a",count=4)}
    with pytest.raises(OwnedFault) as cycle:
        jobs.enumerate("taxonomy","pinned",lambda _n,_r,c,_l:pages[c],work,page_size=1)
    assert cycle.value.code=="invalid_query"
    restarted=CollectionJobs(tmp_path/"queue.sqlite")
    with pytest.raises(OwnedFault) as retained:
        restarted.enumerate("taxonomy","pinned",lambda *_:pytest.fail("completed cursor must be rejected before another query"),work)
    assert retained.value.code=="invalid_query"


def test_page_count_and_completeness_are_actual_obligations(tmp_path):
    jobs=CollectionJobs(tmp_path/"queue.sqlite")
    with pytest.raises(OwnedFault) as incomplete:
        jobs.enumerate("taxonomy","pinned",lambda *_:page([entry(1)],count=2),work)
    assert incomplete.value.code=="incomplete_enumeration"
    with jobs._connect() as db:
        assert db.execute("SELECT COUNT(*) FROM collection_cursors").fetchone()[0]==0


def test_shared_worker_denial_does_not_partially_debit_either_counter(tmp_path):
    aggregate=Budget(8<<20,100,1000)
    resource=resources(tmp_path/"queue.sqlite",budget=aggregate)
    limits={"max_bytes":1<<20,"max_work":100,"max_outputs":1000}
    with resource.worker(limits,65536) as first,resource.worker(limits,65536) as second:
        first.charge(work=70,output=100)
        with pytest.raises(OwnedFault) as denied:second.charge(work=31,output=100)
        assert denied.value.code=="resource_exhausted"
        assert (aggregate.work,aggregate.output_bytes,second.work,second.output_bytes)==(70,100,0,0)
    assert aggregate.reservations==0


def test_effectful_native_reservation_blocks_sibling_and_settles_after_cancel(tmp_path):
    cancelled=[False]
    aggregate=Budget(8<<20,100,1000)
    resource=resources(tmp_path/"queue.sqlite",budget=aggregate,cancelled=lambda:cancelled[0])
    limits={"max_bytes":1<<20,"max_work":100,"max_outputs":1000}
    with resource.worker(limits,65536) as first,resource.worker(limits,65536) as second:
        with first.native_call({"work":90,"output_bytes":900}) as debit:
            with pytest.raises(OwnedFault):second.charge(work=11)
            debit.update(work=23,output=70)
            cancelled[0]=True
        assert (aggregate.work,first.work,aggregate.output_bytes,first.output_bytes)==(23,23,70,70)
        assert resource.pending_work==resource.pending_output==0
        with pytest.raises(OwnedFault):first.charge(work=1)
    assert aggregate.reservations==0


def test_interrupted_native_call_keeps_its_admitted_debit():
    budget=Budget(1<<20,100,1000)
    with pytest.raises(RuntimeError):
        with _native_grant(budget,{"work":40,"output_bytes":200}):
            raise RuntimeError("future interrupted native call without receipt")
    assert (budget.work,budget.output_bytes)==(40,200)


def test_expired_worker_cannot_replace_new_lease_or_lose_retained_target(tmp_path):
    resource=resources(tmp_path/"queue.sqlite")
    jobs=CollectionJobs(tmp_path/"queue.sqlite",resources=resource)
    jobs.enumerate("taxonomy","pinned",lambda *_:page([entry(1)]),work)
    old=jobs.claim(10,5)
    target={"status":"operationally_complete","targetFile":{"revision":"retained"},"work_item":asdict(work(entry(1)))}
    jobs.retain_constructed(old,target)
    current=jobs.claim(16,5)
    assert current["phase"]=="associate" and current["constructed"]
    with pytest.raises(OwnedFault):jobs.require_owned(old,16)
    with pytest.raises(OwnedFault):jobs.complete(old,{"status":"failed"})
    jobs.return_lease(old,"stale_receipt",17)
    jobs.require_owned(current,17)
    jobs.return_lease(current,"cancelled",17)
    jobs.release_job(old);jobs.release_job(current)
    assert resource.budget.reservations==0
