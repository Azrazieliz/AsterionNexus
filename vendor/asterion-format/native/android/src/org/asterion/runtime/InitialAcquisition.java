package org.asterion.runtime;

import java.io.IOException;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;

/**
 * Standalone private acquisition before any package is available. The trusted
 * host supplies its enrolled local evidence key, never a key read from a job.
 * The host reopens the exact original selection, authenticates its current
 * cursor, and signs the returned bytes before retaining the next generation.
 * This local signature is NOT package authority or independent evaluation.
 */
public final class InitialAcquisition {
    private InitialAcquisition() {}

    // Stored V2 journal only. The 64 MiB ABI limit belongs to the existing
    // Work state representation. Numeric/sample spans retain their own caps.
    // JNI independently takes the lower of this and its live native lease.
    static int progressLimit() {
        return (int)Math.min(64L << 20, Math.max(2L << 20, Runtime.getRuntime().maxMemory() / 32));
    }
    // The native stage ABI needs room for independent host-only fields.
    // Never use the package or tensor length as a resident-memory grant.
    static int planLimit() { return Math.min(62 << 20, Math.max(6 << 20, progressLimit())); }
    static int requestLimit() { return progressLimit() / 2; }

    static void admitCopy(int count) throws IOException {
        Runtime runtime = Runtime.getRuntime();
        long free = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory());
        if (count < 0 || count > free / 4)
            throw new IOException("E_RESOURCE_EXHAUSTED: signed journal copy; retry after freeing memory");
    }

    /** Construct an inspectable successor proposal without numerical work,
     * file publication or acceptance. Normal enrollment authenticates it. */
    public static byte[] expandArchitecture(byte[] proposal, byte[] plan) throws IOException {
        if (proposal == null || plan == null || proposal.length == 0 || plan.length == 0 ||
                proposal.length > requestLimit() || plan.length > requestLimit())
            throw new IOException("E_LIMIT: bounded architecture construction inputs required");
        System.loadLibrary("asterion_store");
        admitCopy(proposal.length + plan.length);
        return expand0(proposal.clone(), plan.clone());
    }

    /** Read-only topology preflight. No authority or numerical bytes are
     * transferred here; actual enrollment verifies both signed journals. */
    public static boolean textFoundationCompatible(byte[] donor, byte[] target) throws IOException {
        if (donor == null || target == null || donor.length == 0 || target.length == 0 ||
                donor.length > requestLimit() || target.length > requestLimit())
            throw new IOException("E_LIMIT: bounded foundation compatibility input");
        System.loadLibrary("asterion_store");
        admitCopy(donor.length + target.length);
        return textFoundationCompatible0(donor.clone(), target.clone());
    }

    /** Capability of this exact admitted Java/native artifact. No job is
     * started, and this marker is not a training or publication grant. */
    public static String initialImageProjectionSchema() {
        return "asterion.initial-owned-codec-flow/1";
    }

    /** Exact bundled direct Creator lowering contract. The normal signed
     * lowerFirstStored route does not use InitialResolverBinding. This is
     * an ABI declaration only, not a learned or accepted edition. */
    public static String initialDirectCreatorSchema() {
        return "asterion.initial-owned-direct-creator/1";
    }

    static byte[] checked(byte[] input, byte[] signature, int maximum,
                                  PublicKey key) throws GeneralSecurityException, IOException {
        if (input == null || input.length == 0 || input.length > maximum ||
                signature == null || signature.length == 0 || signature.length > 128) {
            throw new IOException("E_LIMIT: signed acquisition extent");
        }
        // Verify a private copy. No writable reference crosses the
        // verification-to-JNI boundary, including the previous checkpoint.
        admitCopy(input.length);
        byte[] copy = input.clone();
        Signature verifier = Signature.getInstance("SHA256withECDSA");
        verifier.initVerify(key);
        verifier.update(copy);
        if (!verifier.verify(signature.clone())) {
            throw new IOException("E_PERMISSION: unauthenticated acquisition bytes");
        }
        return copy;
    }

    /** Authenticate a portable historical journal against the signer digest
     * independently recovered from its signed embedded edition. The archive's
     * public key never becomes package authority or the new local enrollment.
     * Native recovery separately checks these exact bytes against the edition
     * and revalidates every parameter and optimizer span. */
    public static byte[][] verifyPortableJournal(byte[] requestUtf8, byte[] requestSignature,
            byte[] progressUtf8, byte[] progressSignature, PublicKey historicalKey,
            byte[] independentlyPinnedSignerDigest) throws IOException {
        if (independentlyPinnedSignerDigest == null || independentlyPinnedSignerDigest.length != 32)
            throw new IOException("E_PERMISSION: independently pinned historical signer required");
        try {
            byte[] expected = independentlyPinnedSignerDigest.clone();
            if (!MessageDigest.isEqual(expected, fingerprint(historicalKey)))
                throw new IOException("E_PERMISSION: portable signer differs from authenticated edition");
            return new byte[][] {
                checked(requestUtf8, requestSignature, requestLimit(), historicalKey),
                checked(progressUtf8, progressSignature, progressLimit(), historicalKey)
            };
        } catch (GeneralSecurityException ex) {
            throw new IOException("E_PERMISSION: portable historical journal authentication", ex);
        }
    }

    /** Advance one explicitly enrolled numerical slice, not a package build. */
    public static byte[] advance(byte[] requestUtf8, byte[] requestSignature,
                                 byte[] previousUtf8, byte[] previousSignature,
                                 PublicKey pinnedLocalKey) throws IOException {
        return invoke(requestUtf8, requestSignature, previousUtf8, previousSignature, pinnedLocalKey, null, 0, false, null);
    }

    /** Advance one authenticated private sample window, retaining actual native
     * tensor and optimizer spans. The host chooses only its isolated job path,
     * never a path taken from a request, URI or external storage selection. */
    public static byte[] advanceStored(byte[] requestUtf8, byte[] requestSignature,
                                 byte[] previousUtf8, byte[] previousSignature,
                                 PublicKey pinnedLocalKey, File privateRoot, long maximumBytes) throws IOException {
        if (privateRoot == null) throw new IOException("E_PERMISSION: private job directory required");
        return invoke(requestUtf8, requestSignature, previousUtf8, previousSignature, pinnedLocalKey,
                privateRoot, maximumBytes, false, null);
    }

    /** Refine a compatible acquired intelligence from additional approved
     * originals. Both exact journals are authenticated by the enrolled host
     * key before JNI. Neither graph migration nor quality acceptance is
     * implied by retaining updated parameters. */
    public static byte[] advanceRefinedStored(byte[] requestUtf8, byte[] requestSignature,
            byte[] previousUtf8, byte[] previousSignature, PublicKey pinnedLocalKey,
            File privateRoot, long maximumBytes, byte[] parentRequestUtf8,
            byte[] parentRequestSignature, byte[] parentProgressUtf8, byte[] parentProgressSignature,
            File parentRoot) throws IOException {
        if (privateRoot == null || parentRoot == null ||
                !privateRoot.isAbsolute() || !parentRoot.isAbsolute() ||
                !privateRoot.isDirectory() || !parentRoot.isDirectory() ||
                maximumBytes < (4L << 20) || maximumBytes > 9_007_199_254_740_991L ||
                (previousUtf8 == null) != (previousSignature == null))
            throw new IOException("E_PERMISSION: isolated refinement journals required");
        try {
            byte[] key = fingerprint(pinnedLocalKey);
            byte[] request = checked(requestUtf8, requestSignature, requestLimit(), pinnedLocalKey);
            byte[] previous = previousUtf8 == null ? new byte[0] :
                    checked(previousUtf8, previousSignature, progressLimit(), pinnedLocalKey);
            byte[] parentRequest = checked(parentRequestUtf8, parentRequestSignature, requestLimit(), pinnedLocalKey);
            byte[] parentProgress = checked(parentProgressUtf8, parentProgressSignature, progressLimit(), pinnedLocalKey);
            System.loadLibrary("asterion_store");
            return refined0(request, previous, key,
                    privateRoot.getAbsolutePath().getBytes(StandardCharsets.UTF_8), maximumBytes,
                    parentRequest, parentProgress, parentRoot.getAbsolutePath().getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException ex) {
            throw new IOException("E_PERMISSION: cumulative acquisition authentication", ex);
        }
    }

    /** Explicitly owner-enroll a fresh E07↔E09 shared text foundation.
     * The signed target must contain its matching textFoundationTransfer
     * authority and source binding; native admission checks the complete
     * learned parent topology, exact compatible masters and fresh target
     * optimizer. This never installs a donor dependency or copies media. */
    public static byte[] advanceTextFoundationStored(byte[] requestUtf8, byte[] requestSignature,
            byte[] previousUtf8, byte[] previousSignature, PublicKey pinnedLocalKey,
            File privateRoot, long maximumBytes, byte[] parentRequestUtf8,
            byte[] parentRequestSignature, byte[] parentProgressUtf8, byte[] parentProgressSignature,
            File parentRoot) throws IOException {
        return advanceRefinedStored(requestUtf8, requestSignature, previousUtf8, previousSignature,
                pinnedLocalKey, privateRoot, maximumBytes, parentRequestUtf8, parentRequestSignature,
                parentProgressUtf8, parentProgressSignature, parentRoot);
    }

    /** Start a new learning history from parameters independently recovered
     * from an authenticated embedded edition. The receipt is signed by the
     * enrolled host after native recovery; it cannot invent optimizer history
     * or replace the separate qualification of the resulting candidate. */
    public static byte[] advanceRecoveredStored(byte[] requestUtf8, byte[] requestSignature,
            byte[] previousUtf8, byte[] previousSignature, PublicKey pinnedLocalKey,
            File privateRoot, long maximumBytes, byte[] recoveryUtf8, byte[] recoverySignature)
            throws IOException {
        if (privateRoot == null || !privateRoot.isAbsolute() || !privateRoot.isDirectory() ||
                maximumBytes < (4L << 20) || maximumBytes > 9_007_199_254_740_991L ||
                (previousUtf8 == null) != (previousSignature == null))
            throw new IOException("E_PERMISSION: isolated recovery learning journal required");
        try {
            byte[] key = fingerprint(pinnedLocalKey);
            byte[] request = checked(requestUtf8, requestSignature, requestLimit(), pinnedLocalKey);
            byte[] previous = previousUtf8 == null ? new byte[0] :
                    checked(previousUtf8, previousSignature, progressLimit(), pinnedLocalKey);
            byte[] recovery = checked(recoveryUtf8, recoverySignature, progressLimit(), pinnedLocalKey);
            System.loadLibrary("asterion_store");
            return recovered0(request, previous, key,
                    privateRoot.getAbsolutePath().getBytes(StandardCharsets.UTF_8), maximumBytes, recovery);
        } catch (GeneralSecurityException ex) {
            throw new IOException("E_PERMISSION: recovered learning authentication", ex);
        }
    }

    /** Read back every selected sample and every retained parameter, first
     * moment and variance from the exact retained revision. No optimizer work
     * is performed and no installation or evaluation authority is implied. */
    public static void verifyStored(byte[] requestUtf8, byte[] requestSignature,
                                 byte[] previousUtf8, byte[] previousSignature,
                                 PublicKey pinnedLocalKey, File privateRoot, long maximumBytes) throws IOException {
        if (privateRoot == null || previousUtf8 == null)
            throw new IOException("E_PERMISSION: signed progress and job directory required");
        invoke(requestUtf8, requestSignature, previousUtf8, previousSignature, pinnedLocalKey,
                privateRoot, maximumBytes, true, null);
    }

    /** Run only the signed private sequence component. The host selects the
     * current exact committed checkpoint, never a package, document or URI.
     * Returned UTF-8 is plain data, including E09; it must not be executed,
     * imported as a proposal or mistaken for any form of approval. */
    public static byte[] continueStored(byte[] requestUtf8, byte[] requestSignature,
                                 byte[] previousUtf8, byte[] previousSignature,
                                 PublicKey pinnedLocalKey, File privateRoot, long maximumBytes,
                                 byte[] promptUtf8) throws IOException {
        if (privateRoot == null || previousUtf8 == null || promptUtf8 == null ||
                promptUtf8.length == 0 || promptUtf8.length > 512)
            throw new IOException("E_PERMISSION: exact signed progress, private storage and prompt required");
        return invoke(requestUtf8, requestSignature, previousUtf8, previousSignature, pinnedLocalKey,
                privateRoot, maximumBytes, true, promptUtf8.clone());
    }

    private static byte[] invoke(byte[] requestUtf8, byte[] requestSignature,
                                 byte[] previousUtf8, byte[] previousSignature,
                                 PublicKey pinnedLocalKey, File privateRoot, long maximumBytes,
                                 boolean verify, byte[] prompt) throws IOException {
        if (!(pinnedLocalKey instanceof ECPublicKey) ||
                ((ECPublicKey)pinnedLocalKey).getParams().getCurve().getField().getFieldSize() != 256 ||
                (previousUtf8 == null) != (previousSignature == null)) {
            throw new IOException("E_PERMISSION: expected the enrolled local P-256 key and complete continuation");
        }
        try {
            byte[] key = pinnedLocalKey.getEncoded();
            if (key == null || key.length == 0 || key.length > 512) {
                throw new IOException("E_PERMISSION: invalid local acquisition key");
            }
            byte[] request = checked(requestUtf8, requestSignature, privateRoot == null ? 1 << 20 : requestLimit(), pinnedLocalKey);
            byte[] previous = previousUtf8 == null ? new byte[0] :
                    checked(previousUtf8, previousSignature, privateRoot == null ? 2 << 20 : progressLimit(), pinnedLocalKey);
            System.loadLibrary("asterion_store");
            byte[] fingerprint = MessageDigest.getInstance("SHA-256").digest(key);
            if (privateRoot == null) return advance0(request, previous, fingerprint);
            if (maximumBytes < (4L << 20) || maximumBytes > 9_007_199_254_740_991L ||
                    !privateRoot.isDirectory() || !privateRoot.isAbsolute()) {
                throw new IOException("E_PERMISSION: private component storage grant");
            }
            if (prompt != null) {
                if (!verify) throw new IOException("E_PERMISSION: sequence query must be read only");
                return sequence0(request, previous, fingerprint,
                        privateRoot.getAbsolutePath().getBytes(StandardCharsets.UTF_8), maximumBytes, prompt);
            }
            return stored0(request, previous, fingerprint,
                    privateRoot.getAbsolutePath().getBytes(StandardCharsets.UTF_8), maximumBytes, verify);
        } catch (GeneralSecurityException ex) {
            throw new IOException("E_PERMISSION: local acquisition authentication", ex);
        }
    }

    /**
     * Reopen a complete, single-source acquisition and derive an immutable
     * owned registry record. No package is written or accepted. A private
     * study, including a completed operator study, is not a full curriculum.
     */
    public static byte[] inspectFirstStored(byte[] requestUtf8, byte[] requestSignature,
            byte[] previousUtf8, byte[] previousSignature, PublicKey pinnedLocalKey,
            File privateRoot, long maximumBytes) throws IOException {
        return genesis(requestUtf8, requestSignature, previousUtf8, previousSignature, pinnedLocalKey,
                privateRoot, maximumBytes, new byte[0], 0, 0, new byte[0], null, null);
    }

    /**
     * Lower acquired file-owned entries to the existing neutral private
     * writer. The host owns the new, unpublished chunk stream, discards it
     * entirely on failure, and confirms the separately enrolled operator's
     * signature over the exact returned bytes before using it. This method
     * grants no signing, publication, predecessor or acceptance authority.
     */
    public static byte[] lowerFirstStored(byte[] requestUtf8, byte[] requestSignature,
            byte[] previousUtf8, byte[] previousSignature, PublicKey pinnedLocalKey,
            File privateRoot, long maximumBytes, String namespace, long authorityEpoch,
            long maximumSourceBytes, String seedObservationSha256,
            java.io.OutputStream privateChunkPack) throws IOException {
        if (privateChunkPack == null || namespace == null || namespace.length() != 36 ||
                authorityEpoch < 0 || maximumSourceBytes <= 0 ||
                seedObservationSha256 != null && seedObservationSha256.length() != 64) {
            throw new IOException("E_PERMISSION: private lowering requires exact namespace and grant");
        }
        byte[] seed = seedObservationSha256 == null ? new byte[0] :
                seedObservationSha256.getBytes(StandardCharsets.UTF_8);
        return genesis(requestUtf8, requestSignature, previousUtf8, previousSignature, pinnedLocalKey,
                privateRoot, maximumBytes, namespace.getBytes(StandardCharsets.UTF_8),
                authorityEpoch, maximumSourceBytes, seed, privateChunkPack, null);
    }

    /** Re-derive the exact private lowering, not just its declared hashes.
     * Each public key is selected by independent host enrollment, never from
     * a caller's signed JSON. E09 additionally requires the detached K06/D23
     * observation. No private signing key or URI crosses this boundary. */
    public static byte[] verifyFirstStored(byte[] requestUtf8, byte[] requestSignature,
            byte[] previousUtf8, byte[] previousSignature, PublicKey pinnedLocalKey,
            File privateRoot, long maximumBytes, byte[] lineageUtf8, byte[] lineageSignature,
            byte[] planUtf8, byte[] planSignature, PublicKey pinnedOperatorKey,
            byte[] checkerUtf8, byte[] checkerSignature, PublicKey pinnedCheckerKey) throws IOException {
        try {
            byte[] operator = fingerprint(pinnedOperatorKey);
            if (MessageDigest.isEqual(operator, fingerprint(pinnedLocalKey)))
                throw new IOException("E_PERMISSION: separate operator enrollment required");
            byte[] lineage = checked(lineageUtf8, lineageSignature, 256 << 10, pinnedOperatorKey);
            byte[] plan = checked(planUtf8, planSignature, InitialAcquisition.planLimit(), pinnedOperatorKey);
            byte[] checker = new byte[0], signature = new byte[0], statement = new byte[0];
            if (pinnedCheckerKey != null || checkerUtf8 != null || checkerSignature != null) {
                byte[] observer = fingerprint(pinnedCheckerKey);
                if (MessageDigest.isEqual(observer, operator) ||
                        MessageDigest.isEqual(observer, fingerprint(pinnedLocalKey)) ||
                        checkerSignature == null || checkerSignature.length > 128)
                    throw new IOException("E_PERMISSION: separate K06 checker enrollment required");
                signature = checkerSignature.clone();
                statement = checked(checkerUtf8, signature, 96 << 10, pinnedCheckerKey);
                checker = pinnedCheckerKey.getEncoded().clone();
            }
            return genesis(requestUtf8, requestSignature, previousUtf8, previousSignature,
                    pinnedLocalKey, privateRoot, maximumBytes, new byte[0], 0, 0, new byte[0], null,
                    new byte[][] {lineage, plan, operator, statement, signature, checker});
        } catch (GeneralSecurityException ex) {
            throw new IOException("E_PERMISSION: independent Genesis authentication", ex);
        }
    }

    private static byte[] fingerprint(PublicKey key) throws GeneralSecurityException, IOException {
        if (!(key instanceof ECPublicKey) || ((ECPublicKey)key).getParams() == null ||
                ((ECPublicKey)key).getParams().getCurve().getField().getFieldSize() != 256 ||
                key.getEncoded() == null || key.getEncoded().length == 0 || key.getEncoded().length > 512)
            throw new IOException("E_PERMISSION: independently enrolled P-256 key required");
        // P-256 named-curve X.509 encoding (not a different 256-bit curve).
        byte[] spki = key.getEncoded().clone();
        byte[] prefix = {0x30,0x59,0x30,0x13,0x06,0x07,0x2a,(byte)0x86,0x48,(byte)0xce,0x3d,
                0x02,0x01,0x06,0x08,0x2a,(byte)0x86,0x48,(byte)0xce,0x3d,0x03,0x01,0x07,0x03,0x42,0x00,0x04};
        if (spki.length != prefix.length + 64 ||
                !MessageDigest.isEqual(prefix, java.util.Arrays.copyOf(spki, prefix.length)))
            throw new IOException("E_PERMISSION: canonical P-256 enrollment");
        return MessageDigest.getInstance("SHA-256").digest(spki);
    }

    /** Actual private full Voice acoustic-successor lowering. Both local
     * request/checkpoint pairs are authenticated before entering native.
     * Its full incumbent and private extraction remain read-only; the pack
     * is a candidate representation, never an optimizer receipt or approval. */
    private static byte[] voiceSuccessor(byte[] fullRequest, byte[] fullSignature, byte[] fullCheckpoint, byte[] fullProof,
            File fullRoot, long fullMaximum, byte[] acousticRequest, byte[] acousticSignature, byte[] acousticCheckpoint,
            byte[] acousticProof, File acousticRoot, long acousticMaximum, PublicKey key, String namespace,
            long epoch, long sourceMaximum, java.io.OutputStream pack, byte[] plan) throws IOException {
        if (fullRoot == null || acousticRoot == null || !fullRoot.isAbsolute() || !acousticRoot.isAbsolute() ||
                !fullRoot.equals(fullRoot.getCanonicalFile()) || !acousticRoot.equals(acousticRoot.getCanonicalFile()) ||
                !fullRoot.isDirectory() || !acousticRoot.isDirectory() || fullRoot.equals(acousticRoot) ||
                fullMaximum < (4L << 20) || acousticMaximum < (4L << 20) ||
                fullMaximum > 9_007_199_254_740_991L || acousticMaximum > 9_007_199_254_740_991L || plan == null ||
                plan.length > planLimit() || namespace == null)
            throw new IOException("E_PERMISSION: isolated exact Voice successor authorities required");
        try {
            byte[] signer=fingerprint(key);
            byte[] f=checked(fullRequest,fullSignature,requestLimit(),key);
            byte[] z=checked(fullCheckpoint,fullProof,progressLimit(),key);
            byte[] a=checked(acousticRequest,acousticSignature,requestLimit(),key);
            byte[] b=checked(acousticCheckpoint,acousticProof,progressLimit(),key);
            admitCopy(f.length+z.length+a.length+b.length+plan.length);
            System.loadLibrary("asterion_store");
            return voiceSuccessor0(f,z,fullRoot.getAbsolutePath().getBytes(StandardCharsets.UTF_8),fullMaximum,
                    a,b,acousticRoot.getAbsolutePath().getBytes(StandardCharsets.UTF_8),acousticMaximum,signer,
                    namespace.getBytes(StandardCharsets.UTF_8),epoch,sourceMaximum,pack,plan.clone());
        } catch (GeneralSecurityException ex) {
            throw new IOException("E_PERMISSION: exact dual Voice journals require authenticated enrollment",ex);
        }
    }
    public static byte[] inspectVoiceSuccessorStored(byte[] fullRequest, byte[] fullSignature, byte[] fullCheckpoint, byte[] fullProof,
            File fullRoot, long fullMaximum, byte[] acousticRequest, byte[] acousticSignature, byte[] acousticCheckpoint,
            byte[] acousticProof, File acousticRoot, long acousticMaximum, PublicKey key) throws IOException {
        return voiceSuccessor(fullRequest,fullSignature,fullCheckpoint,fullProof,fullRoot,fullMaximum,
                acousticRequest,acousticSignature,acousticCheckpoint,acousticProof,acousticRoot,acousticMaximum,key,"",0,0,null,new byte[0]);
    }
    public static byte[] lowerVoiceSuccessorStored(byte[] fullRequest, byte[] fullSignature, byte[] fullCheckpoint, byte[] fullProof,
            File fullRoot, long fullMaximum, byte[] acousticRequest, byte[] acousticSignature, byte[] acousticCheckpoint,
            byte[] acousticProof, File acousticRoot, long acousticMaximum, PublicKey key, String namespace,long epoch,
            long sourceMaximum,java.io.OutputStream pack) throws IOException {
        if(pack==null)throw new IOException("E_PERMISSION: private successor pack sink required");
        return voiceSuccessor(fullRequest,fullSignature,fullCheckpoint,fullProof,fullRoot,fullMaximum,
                acousticRequest,acousticSignature,acousticCheckpoint,acousticProof,acousticRoot,acousticMaximum,key,namespace,epoch,sourceMaximum,pack,new byte[0]);
    }
    public static byte[] verifyVoiceSuccessorStored(byte[] fullRequest, byte[] fullSignature, byte[] fullCheckpoint, byte[] fullProof,
            File fullRoot, long fullMaximum, byte[] acousticRequest, byte[] acousticSignature, byte[] acousticCheckpoint,
            byte[] acousticProof, File acousticRoot, long acousticMaximum, PublicKey key,String namespace,long epoch,byte[] plan) throws IOException {
        if(plan==null||plan.length==0)throw new IOException("E_PERMISSION: exact candidate plan required");
        return voiceSuccessor(fullRequest,fullSignature,fullCheckpoint,fullProof,fullRoot,fullMaximum,
                acousticRequest,acousticSignature,acousticCheckpoint,acousticProof,acousticRoot,acousticMaximum,key,namespace,epoch,0,null,plan);
    }
    /** Materialize the exact composite masters + both Adam moments under
     * an isolated fresh job. The result is a signed warm origin candidate,
     * not a historical completed full acquisition. */
    public static byte[] recoverVoiceSuccessorStored(byte[] fullRequest,byte[] fullSignature,byte[] fullCheckpoint,byte[] fullProof,
            File fullRoot,long fullMaximum,byte[] acousticRequest,byte[] acousticSignature,byte[] acousticCheckpoint,byte[] acousticProof,
            File acousticRoot,long acousticMaximum,PublicKey key,File target,long maximum,String job,String namespace,String revision,String model) throws IOException {
        return recoverVoiceSuccessor(fullRequest,fullSignature,fullCheckpoint,fullProof,fullRoot,fullMaximum,acousticRequest,acousticSignature,acousticCheckpoint,acousticProof,acousticRoot,acousticMaximum,key,key,target,maximum,job,namespace,revision,model,false);
    }
    /** Imported historical keys are pinned independently by the authenticated composite package. */
    public static byte[] recoverVoiceSuccessorPortable(byte[] fullRequest,byte[] fullSignature,byte[] fullCheckpoint,byte[] fullProof,
            File fullRoot,long fullMaximum,byte[] acousticRequest,byte[] acousticSignature,byte[] acousticCheckpoint,byte[] acousticProof,
            File acousticRoot,long acousticMaximum,PublicKey historical,PublicKey enrolled,File target,long maximum,String job,String namespace,String revision,String model) throws IOException {
        return recoverVoiceSuccessor(fullRequest,fullSignature,fullCheckpoint,fullProof,fullRoot,fullMaximum,acousticRequest,acousticSignature,acousticCheckpoint,acousticProof,acousticRoot,acousticMaximum,historical,enrolled,target,maximum,job,namespace,revision,model,true);
    }
    private static byte[] recoverVoiceSuccessor(byte[] fullRequest,byte[] fullSignature,byte[] fullCheckpoint,byte[] fullProof,
            File fullRoot,long fullMaximum,byte[] acousticRequest,byte[] acousticSignature,byte[] acousticCheckpoint,byte[] acousticProof,
            File acousticRoot,long acousticMaximum,PublicKey key,PublicKey enrolled,File target,long maximum,String job,String namespace,String revision,String model,boolean portable) throws IOException {
        if(fullRoot==null||acousticRoot==null||target==null||!fullRoot.isAbsolute()||!acousticRoot.isAbsolute()||!target.isAbsolute()||
                !fullRoot.equals(fullRoot.getCanonicalFile())||!acousticRoot.equals(acousticRoot.getCanonicalFile())||
                !target.equals(target.getCanonicalFile())||!fullRoot.isDirectory()||!acousticRoot.isDirectory()||!target.isDirectory()||
                target.equals(fullRoot)||target.equals(acousticRoot)||fullRoot.equals(acousticRoot)||maximum< (4L<<20)||
                maximum>9_007_199_254_740_991L||job==null||namespace==null||revision==null||model==null)
            throw new IOException("E_PERMISSION: isolated exact composite Voice recovery work required");
        try{
            byte[] signer=fingerprint(key);
            byte[] f=checked(fullRequest,fullSignature,requestLimit(),key),z=checked(fullCheckpoint,fullProof,progressLimit(),key);
            byte[] a=checked(acousticRequest,acousticSignature,requestLimit(),key),b=checked(acousticCheckpoint,acousticProof,progressLimit(),key);
            admitCopy(f.length+z.length+a.length+b.length);
            System.loadLibrary("asterion_store");
            return voiceSuccessorRecovery0(f,z,fullRoot.getAbsolutePath().getBytes(StandardCharsets.UTF_8),fullMaximum,
                a,b,acousticRoot.getAbsolutePath().getBytes(StandardCharsets.UTF_8),acousticMaximum,signer,
                target.getAbsolutePath().getBytes(StandardCharsets.UTF_8),maximum,job.getBytes(StandardCharsets.UTF_8),
                namespace.getBytes(StandardCharsets.UTF_8),revision.getBytes(StandardCharsets.UTF_8),model.getBytes(StandardCharsets.UTF_8),fingerprint(enrolled),portable);
        }catch(GeneralSecurityException ex){throw new IOException("E_PERMISSION: exact composite Voice recovery enrollment",ex);}
    }
    private static native byte[] voiceSuccessorRecovery0(byte[] full,byte[] fullCheckpoint,byte[] fullPath,long fullMaximum,
            byte[] acoustic,byte[] acousticCheckpoint,byte[] acousticPath,long acousticMaximum,byte[] signer,byte[] target,long maximum,
            byte[] job,byte[] namespace,byte[] revision,byte[] model,byte[] enrolled,boolean portable);
    private static native byte[] voiceSuccessor0(byte[] full,byte[] fullCheckpoint,byte[] fullPath,long fullMaximum,
            byte[] acoustic,byte[] acousticCheckpoint,byte[] acousticPath,long acousticMaximum,byte[] signer,
            byte[] namespace,long epoch,long maximum,java.io.OutputStream pack,byte[] verificationPlan);

    private static byte[] genesis(byte[] requestUtf8, byte[] requestSignature,
            byte[] previousUtf8, byte[] previousSignature, PublicKey pinnedLocalKey,
            File privateRoot, long maximumBytes, byte[] namespace, long epoch,
            long sourceBytes, byte[] seed, java.io.OutputStream pack, byte[][] review)
            throws IOException {
        if (privateRoot == null || !privateRoot.isAbsolute() || !privateRoot.isDirectory() ||
                maximumBytes < (4L << 20) || maximumBytes > 9_007_199_254_740_991L)
            throw new IOException("E_PERMISSION: private acquisition storage grant required");
        try {
            byte[] key = fingerprint(pinnedLocalKey);
            byte[] request = checked(requestUtf8, requestSignature, requestLimit(), pinnedLocalKey);
            byte[] progress = checked(previousUtf8, previousSignature, progressLimit(), pinnedLocalKey);
            System.loadLibrary("asterion_store");
            return genesis0(request, progress, key,
                    privateRoot.getAbsolutePath().getBytes(StandardCharsets.UTF_8), maximumBytes,
                    namespace, epoch, sourceBytes, seed, pack, review);
        } catch (GeneralSecurityException ex) {
            throw new IOException("E_PERMISSION: local acquisition authentication", ex);
        }
    }

    private static native byte[] genesis0(byte[] request, byte[] progress, byte[] keyDigest,
            byte[] privatePath, long maximumBytes, byte[] namespace, long epoch, long sourceBytes,
            byte[] seed, java.io.OutputStream pack, byte[][] review) throws IOException;

    /** Reopen authenticated learned weights and compare on a disjoint signed
     * sealed bank. The heldout bytes never cross the optimizer. */
    public static byte[] evaluateLaboratory(byte[] requestUtf8,byte[] requestSignature,byte[] progressUtf8,byte[] progressSignature,
            PublicKey key,File privateRoot,long maximumBytes,byte[] holdoutUtf8,byte[] holdoutSignature)throws IOException{
        if(privateRoot==null||!privateRoot.isAbsolute()||!privateRoot.isDirectory()||maximumBytes<(4L<<20))
            throw new IOException("E_PERMISSION: isolated laboratory journal required");
        try{
            byte[] request=checked(requestUtf8,requestSignature,requestLimit(),key);
            byte[] progress=checked(progressUtf8,progressSignature,progressLimit(),key);
            byte[] holdout=checked(holdoutUtf8,holdoutSignature,requestLimit(),key);
            System.loadLibrary("asterion_store");
            return laboratoryEvaluate0(request,progress,fingerprint(key),privateRoot.getAbsolutePath().getBytes(StandardCharsets.UTF_8),maximumBytes,holdout);
        }catch(GeneralSecurityException ex){throw new IOException("E_PERMISSION: laboratory observation authentication",ex);}
    }
    /** Read exact acquired E08 visual features, fit an explicitly reviewed
     * aperture concept population or serve an explicit query aperture. These
     * are separate, uncalibrated Review-only observations, never a package,
     * production recognition or canonical action. The enrolled host signs
     * the actual source bytes and current owner-reviewed labels. */
    public static byte[] observeRawRecognitionApertures(byte[] requestUtf8,byte[] requestSignature,
            byte[] progressUtf8,byte[] progressSignature,PublicKey key,File privateRoot,long maximumBytes,
            byte[] sourceUtf8,byte[] sourceSignature)throws IOException{
        return evaluateLaboratory(requestUtf8,requestSignature,progressUtf8,progressSignature,key,
                privateRoot,maximumBytes,sourceUtf8,sourceSignature);
    }
    private static native byte[] laboratoryEvaluate0(byte[] request,byte[] previous,byte[] keyDigest,byte[] privatePath,long maximumBytes,byte[] holdout)throws IOException;

    private static native byte[] sequence0(byte[] request, byte[] previous, byte[] keyDigest,
            byte[] privatePath, long maximumBytes, byte[] prompt) throws IOException;
    private static native byte[] refined0(byte[] request, byte[] previous, byte[] keyDigest,
            byte[] privatePath, long maximumBytes, byte[] parentRequest, byte[] parentProgress,
            byte[] parentPath) throws IOException;
    private static native byte[] stored0(byte[] request, byte[] previous, byte[] keyDigest,
            byte[] privatePath, long maximumBytes, boolean verify) throws IOException;
    private static native byte[] advance0(byte[] request, byte[] previous, byte[] keyDigest)
            throws IOException;
    private static native byte[] expand0(byte[] proposal, byte[] plan) throws IOException;
    private static native boolean textFoundationCompatible0(byte[] donor, byte[] target) throws IOException;
    private static native byte[] recovered0(byte[] request, byte[] previous, byte[] keyDigest,
            byte[] privatePath, long maximumBytes, byte[] recovery) throws IOException;
}
