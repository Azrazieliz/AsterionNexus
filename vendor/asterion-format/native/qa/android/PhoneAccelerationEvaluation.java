package org.asterion.runtime;

import android.content.Context;
import android.os.Build;
import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.MessageDigest;
import android.util.Base64;

/**
 * Independent evaluator-host orchestration. This test-only source is excluded
 * from the production AAR. The caller supplies its own evaluator identity and
 * the independently pinned installed build digest; no test key is embedded.
 */
public final class PhoneAccelerationEvaluation {
    private PhoneAccelerationEvaluation() {}
    private static final String[] CASES={
        "gpu-aligned","gpu-tails-bias","gpu-batched","htp-linear","htp-batched",
        "heterogeneous","optimizer","dependency-wave","reverse-wave","fallback",
        "pre-cancel","low-memory","vulkan-inflight-revoke","vulkan-loss-recovery",
        "htp-inflight-revoke","thermal-recovery","inference-spill"
    };
    public static String run(Context context,String sourceCommit,String installedBuildSha256,String challenge,
                             long memoryBytes,long work,PrivateKey evaluatorKey,PublicKey evaluatorPublic) throws Exception {
        if(!sourceCommit.matches("[0-9a-f]{40}")||!installedBuildSha256.matches("[0-9a-f]{64}")||
                !challenge.matches("[0-9a-f]{64}")||evaluatorKey==null||evaluatorPublic==null)
            throw new IllegalArgumentException("independently pinned source, installed build, challenge and signer required");
        JSONArray cases=new JSONArray();boolean all=true;
        for(String name:CASES){
            JSONObject actual;
            try {
                actual=new JSONObject(PhoneNativeAccelerationFixture.run(context,name,memoryBytes,work));
                if(!"asterion.sm8850-integrated-fixture-observation/1".equals(actual.optString("schema"))||
                   !name.equals(actual.optString("case"))||actual.optBoolean("qualified",true))
                    throw new IllegalStateException("unbound numerical fixture observation");
            } catch(Exception error) {
                actual=new JSONObject().put("case",name).put("result",new JSONObject().put("assertionsPassed",false)
                    .put("error",error.getClass().getName()+": "+String.valueOf(error.getMessage())));
            }
            all &= actual.getJSONObject("result").optBoolean("assertionsPassed",false);
            cases.put(actual);
        }
        JSONObject body=new JSONObject().put("schema","asterion.sm8850-independent-fixture-batch/1")
            .put("sourceCommit",sourceCommit).put("installedBuildSha256",installedBuildSha256).put("challenge",challenge)
            .put("manufacturer",Build.MANUFACTURER).put("model",Build.MODEL).put("fingerprint",Build.FINGERPRINT)
            .put("sdk",Build.VERSION.SDK_INT).put("memoryBytesPerCase",memoryBytes).put("workPerCase",work)
            .put("allAssertionsPassed",all).put("qualificationGranted",false).put("cases",cases);
        // Sign the exact encoded payload, not a separately reserialized object.
        byte[] bytes=body.toString().getBytes(StandardCharsets.UTF_8);
        Signature signature=Signature.getInstance("Ed25519");signature.initSign(evaluatorKey);
        signature.update("ASTERION/SM8850/FIXTURE-BATCH/1\n".getBytes(StandardCharsets.UTF_8));signature.update(bytes);
        byte[] proof=signature.sign();
        Signature verifier=Signature.getInstance("Ed25519");verifier.initVerify(evaluatorPublic);
        verifier.update("ASTERION/SM8850/FIXTURE-BATCH/1\n".getBytes(StandardCharsets.UTF_8));verifier.update(bytes);
        if(!verifier.verify(proof))throw new SecurityException("independent evaluator identity mismatch");
        return new JSONObject().put("encoding","base64-utf8-json").put("algorithm","Ed25519")
            .put("body",Base64.encodeToString(bytes,Base64.NO_WRAP))
            .put("bodySha256",Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes),Base64.NO_WRAP))
            .put("evaluatorPublicKey",Base64.encodeToString(evaluatorPublic.getEncoded(),Base64.NO_WRAP))
            .put("signature",Base64.encodeToString(proof,Base64.NO_WRAP)).toString();
    }
}
