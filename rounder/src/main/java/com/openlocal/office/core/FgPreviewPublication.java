package com.openlocal.office.core;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.util.concurrent.locks.ReentrantLock;

/** Keep private staging independent of the shared read/eviction lock.
 * The lock only protects the publication decision and atomic commit.
 * Generation locks may still serialize work for the same identity. */
final class FgPreviewPublication {
    @FunctionalInterface interface Operation<T>{T run()throws Exception;}
    @FunctionalInterface interface Commit<S,T>{T run(S staged)throws Exception;}
    private FgPreviewPublication(){}
    static <T> T locked(ReentrantLock local,File lockFile,Operation<T> operation)throws Exception{
        local.lockInterruptibly();
        try{
            File dir=lockFile.getParentFile();
            if(!dir.isDirectory()&&!dir.mkdirs()&&!dir.isDirectory())throw new IOException("Derived cache unavailable");
            try(RandomAccessFile owner=new RandomAccessFile(lockFile,"rw");
                FileLock ignored=owner.getChannel().lock()){
                return operation.run();
            }
        }finally{local.unlock();}
    }
    static <S extends AutoCloseable,T> T stageAndCommit(ReentrantLock local,File lockFile,
            Operation<S> prepare,Commit<S,T> commit)throws Exception{
        try(S stage=prepare.run()){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Preview publication cancelled");
            return locked(local,lockFile,()->{
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Preview publication cancelled");
                return commit.run(stage);
            });
        }
    }
}
