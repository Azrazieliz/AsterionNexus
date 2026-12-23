package org.asterion.runtime;

import java.util.concurrent.atomic.AtomicInteger;

/** JVM-only deterministic regression for worker/descendant release ordering. */
public final class ViewReleaseBarrierTest {
    private static void require(boolean value){if(!value)throw new AssertionError();}
    public static void main(String[] args){
        AtomicInteger releases=new AtomicInteger();
        ViewReleaseBarrier parent=new ViewReleaseBarrier();
        ViewReleaseBarrier child=new ViewReleaseBarrier();
        require(parent.retain());require(child.retain());
        require(parent.beginClose(releases::incrementAndGet));
        require(child.beginClose(parent::release));
        require(!parent.retain());require(!child.retain());
        parent.release();child.release();
        require(releases.get()==0);
        child.release();
        require(releases.get()==1);
        require(!parent.beginClose(null));
        ViewReleaseBarrier pending=new ViewReleaseBarrier();
        require(pending.retain());pending.release();
        require(pending.beginClose(releases::incrementAndGet));
        pending.release();require(releases.get()==2);
        ViewReleaseBarrier childFirst=new ViewReleaseBarrier();
        require(childFirst.retain());require(childFirst.beginClose(releases::incrementAndGet));
        childFirst.release();require(releases.get()==2);
        childFirst.release();require(releases.get()==3);
        System.out.println("ViewReleaseBarrierTest passed");
    }
}
