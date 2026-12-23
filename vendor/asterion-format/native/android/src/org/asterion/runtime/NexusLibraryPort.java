package org.asterion.runtime;

import android.os.CancellationSignal;
import android.util.Base64;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONObject;

/** One session's private read-only port. At most one sequential descriptor
 * is retained, no provider URI, FD, path or signing right enters file code.
 * The shared Nexus client itself never acquires stream state. */
final class NexusLibraryPort {
    private final NexusCorpusClient client;
    private final AtomicLong cancellation=new AtomicLong();
    private volatile CancellationSignal signal;
    private NexusLibraryOriginal original;
    private String token,asset,pin;
    private long position,maximum,openedAt;
    private boolean closed;
    NexusLibraryPort(NexusCorpusClient client){this.client=client;}
    void cancel(){cancellation.incrementAndGet();CancellationSignal active=signal;if(active!=null)active.cancel();}
    private void release()throws IOException {
        NexusLibraryOriginal source=original;
        original=null;token=null;asset=null;pin=null;signal=null;position=0;maximum=0;
        if(source!=null)source.close();
    }
    synchronized void close(){closed=true;cancel();try{release();}catch(IOException ignored){}}
    private void live()throws IOException{
        NexusCorpusClient.require(!closed,"E_UNAVAILABLE: Library session closed");
        if(original!=null&&openedAt!=cancellation.get())release();
    }
    private void check(JSONObject request)throws Exception{
        NexusCorpusClient.require(original!=null&&token.equals(request.getString("stream"))&&
            asset.equals(request.getString("assetId"))&&pin.equals(request.getString("contentPin")),
            "E_STALE: exact session-local Library stream required");
        NexusCorpusClient.require(openedAt==cancellation.get(),"E_CANCELLED: Library stream cancelled");
    }
    @SuppressWarnings("unused")
    private synchronized String dispatchLibraryRead(String encoded,int maxReply)throws IOException{
        try{
            live();
            NexusCorpusClient.require(encoded!=null&&encoded.length()<=65536&&maxReply>=4096&&maxReply<=256*1024,
                "E_RESOURCE: native Library call extent");
            JSONObject request=new JSONObject(encoded),data;
            String operation=request.getString("operation");
            switch(operation){
                case "originalStreamOpen":{
                    NexusCorpusClient.require(original==null,"E_CONFLICT: close the prior Library stream before opening another");
                    long limit=request.getLong("maximumBytes");
                    NexusCorpusClient.require(limit>0,"E_RESOURCE: finite original stream grant required");
                    long epoch=cancellation.get();CancellationSignal next=new CancellationSignal();signal=next;
                    try{
                        original=client.libraryOriginal(request.getString("assetToken"),next);
                        JSONObject info=original.metadata();
                        asset=info.getString("assetId");
                        pin=info.isNull("sourceRevision")?NexusCorpusClient.nonempty(info,"originalSha256"):NexusCorpusClient.nonempty(info,"sourceRevision");
                        NexusCorpusClient.require(asset.equals(request.getString("assetId"))&&pin.equals(request.getString("contentPin"))&&
                            epoch==cancellation.get(),"E_STALE: Library original retargeted or cancelled");
                        token=UUID.randomUUID().toString();openedAt=epoch;maximum=limit;position=0;
                        data=info.put("stream",token).put("contentPin",pin).put("offset",0)
                            .put("maximumBytes",maximum).put("wholeOriginalVerifiedByRead",false);
                    }catch(Exception failure){release();throw failure;}
                    break;
                }
                case "originalStreamNext":{
                    check(request);
                    int length=request.getInt("length");
                    NexusCorpusClient.require(length>0&&length<=32768&&request.getLong("offset")==position&&length*2L<=maxReply/2,
                        "E_RESOURCE: bounded next Library original block at exact offset");
                    long start=position;
                    long remaining=maximum-position;
                    byte[] bytes=new byte[(int)Math.min(length,Math.max(1,remaining))];
                    try{
                        int count=original.readNext(bytes,0,bytes.length);
                        boolean end=count<0;if(end)count=0;
                        NexusCorpusClient.require(count<=remaining&&(count>0||end)&&openedAt==cancellation.get(),
                            "E_RESOURCE: original exceeds stream grant or stream cancelled");
                        position+=count;
                        data=new JSONObject().put("stream",token).put("assetId",asset).put("contentPin",pin)
                            .put("offset",start).put("nextOffset",position).put("bytes",count).put("end",end)
                            .put("encoding","base64").put("data",Base64.encodeToString(bytes,0,count,Base64.NO_WRAP))
                            .put("wholeOriginalVerifiedByRead",false);
                        if(end)release();
                    }catch(Exception failure){release();throw failure;}
                    break;
                }
                case "originalStreamClose":
                    check(request);
                    data=new JSONObject().put("closed",true).put("stream",token)
                        .put("assetId",asset).put("contentPin",pin);
                    release();break;
                default:return client.dispatchLibraryRead(encoded,maxReply);
            }
            String reply=new JSONObject().put("operation",operation).put("data",data)
                .put("claimsCanonicalTruth",false).put("authorityWrite",false).toString();
            if(reply.getBytes(StandardCharsets.UTF_8).length>maxReply){release();throw new IOException("E_RESOURCE: bounded Library stream reply");}
            return reply;
        }catch(IOException failure){throw failure;}
        catch(Exception failure){throw new IOException("E_UNAVAILABLE: session-local Library stream",failure);}
    }
}
