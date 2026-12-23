package org.asterion.runtime;

import android.app.job.JobParameters;
import android.app.job.JobService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Durable local worker supplied by the library, hosted in the embedding
 * application's process. Android interruption cancels the exact native call;
 * its signed output is inspected on restart instead of blindly resubmitted. */
public final class NexusAssetJobService extends JobService {
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private volatile AtomicBoolean stopped=new AtomicBoolean();
    @Override public boolean onStartJob(JobParameters parameters) {
        AtomicBoolean token=new AtomicBoolean();stopped=token;
        worker.execute(()->{boolean pending=NexusAssetReceiver.get(this).drain(token);if(!token.get())jobFinished(parameters,pending);});
        return true;
    }
    @Override public boolean onStopJob(JobParameters parameters) {
        stopped.set(true);NexusAssetReceiver.get(this).stop();return true;
    }
    @Override public void onDestroy(){stopped.set(true);NexusAssetReceiver.get(this).stop();worker.shutdown();super.onDestroy();}
}
