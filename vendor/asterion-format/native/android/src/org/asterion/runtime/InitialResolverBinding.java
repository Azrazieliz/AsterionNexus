package org.asterion.runtime;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Read-only admission of a distinct acquired E07 request resolver before its
 * first package exists. The caller must hold both host job leases, obtain a
 * current separately approved scope and pin all keys outside that document.
 * This never opens an E07 package, exports a parameter, signs a claim or
 * transfers execution, qualification or publication rights to either job.
 *
 * The exact signed bytes are compact ASCII JSON, fields sorted, no escapes,
 * one purpose and no optional fields. The only numbers are bounded positive
 * UTC millisecond integers. Reencoding them here prevents platform JSON
 * coercion, duplicate keys and ignored fields from broadening the grant.
 */
public final class InitialResolverBinding {
    private InitialResolverBinding() {}

    private static final String SCHEMA = "asterion.initial-native-resolver-pair/1";
    private static final String LOWERING = "asterion.initial-native-genesis-pair-lowering/1";
    private static final String CREATOR = "asterion.initial-native-genesis-creator-lowering/1";
    private static final String OPERATIONAL_CREATOR = "asterion.integrated-creator-initialization/1";
    private static final String[] PINS = {"approvalBinding", "checkpointSha256", "job",
            "modelRevision", "profile", "requestSha256", "selectorDigest"};
    private static final String[] WRITING = {"discourse-plan", "discourse-revision",
            "language-realization", "document-revision", "semantic-repair",
            "duplex-semantic-parser", "semantic-entailment"};

    private static void require(boolean valid, String reason) throws IOException {
        if (!valid) throw new IOException("E_PERMISSION: resolver pair " + reason);
    }

    private static String hash(byte[] raw) throws GeneralSecurityException {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw);
        StringBuilder text = new StringBuilder(64);
        for (byte b : digest) text.append(Character.forDigit((b & 255) >>> 4, 16))
                .append(Character.forDigit(b & 15, 16));
        return text.toString();
    }

    private static String fingerprint(PublicKey key) throws IOException, GeneralSecurityException {
        require(key instanceof ECPublicKey, "expected independently enrolled P-256 key");
        byte[] spki = key.getEncoded();
        // Same named-curve and uncompressed point requirement as the journal.
        byte[] prefix = {0x30,0x59,0x30,0x13,0x06,0x07,0x2a,(byte)0x86,0x48,(byte)0xce,0x3d,
                0x02,0x01,0x06,0x08,0x2a,(byte)0x86,0x48,(byte)0xce,0x3d,0x03,0x01,0x07,0x03,0x42,0x00,0x04};
        require(spki != null && spki.length == prefix.length + 64 &&
                MessageDigest.isEqual(prefix, Arrays.copyOf(spki, prefix.length)), "key encoding");
        return hash(spki);
    }

    private static String text(JSONObject row, String name) throws IOException, JSONException {
        Object val = row.get(name);
        require(val instanceof String, "non-string field");
        return (String)val;
    }

    private static String selection(JSONObject job, boolean resolver)
            throws IOException, JSONException {
        StringBuilder out = new StringBuilder("{");
        for (String key : PINS) {
            String value = text(job, key);
            if ("job".equals(key))
                require(value.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"), "job UUID");
            else if ("profile".equals(key))
                require(resolver ? "E07".equals(value) : value.matches("E0(?:[1-6]|8|9)"), "role");
            else require(value.matches("[a-f0-9]{64}") && !value.matches("0{64}"), "invalid digest");
            if (out.length() != 1) out.append(',');
            out.append('"').append(key).append("\":\"").append(value).append('"');
        }
        return out.append('}').toString();
    }

    private static void live(long from, long until) throws IOException {
        long now = System.currentTimeMillis();
        require(0 < from && from <= now && now < until && until <= 9007199254740991L,
                "grant expired or not yet valid");
    }

    private static File home(File root, String job) throws IOException {
        require(root != null && root.isAbsolute() && "spans".equals(root.getName()) &&
                root.equals(root.getCanonicalFile()) && root.isDirectory(), "storage path");
        File owner = root.getParentFile();
        require(owner != null && job.equals(owner.getName()), "job storage");
        File directory = owner.getParentFile();
        require(directory != null && "nexus-creator-components".equals(directory.getName()),
                "private workspace");
        return directory;
    }

    private static void reopen(JSONObject pin, boolean resolver, byte[] request,
            byte[] requestSignature, byte[] checkpoint, byte[] checkpointSignature,
            PublicKey host, File spans, long maximum)
            throws IOException, GeneralSecurityException, JSONException {
        require(request != null && request.length > 0 && request.length <= InitialAcquisition.requestLimit() &&
                checkpoint != null && checkpoint.length > 0 && checkpoint.length <= InitialAcquisition.progressLimit(),
                "signed input bounds");
        InitialAcquisition.admitCopy(request.length + checkpoint.length);
        byte[] exactRequest = request.clone();
        byte[] exactCheckpoint = checkpoint.clone();
        require(text(pin, "requestSha256").equals(hash(exactRequest)) &&
                text(pin, "checkpointSha256").equals(hash(exactCheckpoint)), "stale signed inputs");
        // This is the actual native readback, not imported JSON or a host flag.
        // It verifies the weighted cursor, all consumed objectives/originals,
        // full role coverage, every retained span and actual AdamW movement.
        byte[] raw = InitialAcquisition.inspectFirstStored(exactRequest, requestSignature,
                exactCheckpoint, checkpointSignature, host, spans, maximum);
        require(raw != null && raw.length > 0 && raw.length <= InitialAcquisition.progressLimit(), "registry bounds");
        JSONObject row = new JSONObject(new String(raw, StandardCharsets.UTF_8));
        require("asterion.initial-native-model-registry/1".equals(row.get("schema")) &&
                fingerprint(host).equals(row.get("signerSha256")), "untrusted registry");
        for (String key : PINS)
            require(pin.get(key).equals(row.get(key)), "selection mismatch: " + key);
        for (String key : new String[] {"packageCreated","qualityVerified","accepted","canonicalWrite"})
            require(Boolean.FALSE.equals(row.get(key)), "not a private acquired candidate");
        JSONObject selector = row.getJSONObject("selector");
        JSONObject manifest = row.getJSONObject("manifest");
        require(pin.get("job").equals(selector.get("model")) &&
                pin.get("modelRevision").equals(selector.get("revision")) &&
                "asterion.initial-native-owned-model/1".equals(manifest.get("schema")) &&
                "asterion-developed".equals(manifest.get("origin")) &&
                "trained_candidate".equals(manifest.get("state")) &&
                pin.get("profile").equals(manifest.getJSONObject("architecture").get("profile")) &&
                manifest.getJSONArray("acceptance").length() == 0, "manifest identity");
        if (!resolver) return;
        require(Boolean.TRUE.equals(row.get("productionSourceBound")), "unbound E07 source");
        JSONArray components = manifest.getJSONArray("acquisition_components");
        JSONArray lineage = manifest.getJSONArray("lineage");
        require(components.length() == WRITING.length && lineage.length() == 1, "E07 manifest");
        Set<String> required = new HashSet<>(Arrays.asList(WRITING));
        for (int i = 0; i < components.length(); ++i)
            require(required.remove(components.get(i)), "duplicate or unknown E07 component");
        JSONObject source = lineage.getJSONObject(0);
        for (String name : new String[] {"job","requestSha256","checkpointSha256","approvalBinding"})
            require(pin.get(name).equals(source.get(name)), "unbound E07 acquisition");
        require(row.get("signerSha256").equals(source.get("signerSha256")), "E07 signer");
        JSONArray stages = source.getJSONArray("stages");
        JSONObject cursors = source.getJSONObject("cursors");
        Set<String> completed = new HashSet<>();
        require(stages.length() == cursors.length() && stages.length() <= 128, "E07 stage count");
        for (int i = 0; i < stages.length(); ++i) {
            String role = text(stages.getJSONObject(i), "component");
            require(cursors.getLong("stage-" + i) > 0 && Arrays.asList(WRITING).contains(role),
                    "unvisited or out-of-scope E07 stage");
            completed.add(role);
        }
        require(completed.size() == WRITING.length, "missing E07 stage");
    }

    public static byte[] inspectPairedStored(
            byte[] targetRequest, byte[] targetSignature, byte[] targetProgress,
            byte[] targetProgressSignature, PublicKey targetHost, File targetRoot, long targetMaximum,
            byte[] resolverRequest, byte[] resolverSignature, byte[] resolverProgress,
            byte[] resolverProgressSignature, PublicKey resolverHost, File resolverRoot, long resolverMaximum,
            byte[] scopeUtf8, byte[] signatureDer, PublicKey pinnedOperator) throws IOException {
        try {
            require(scopeUtf8 != null && scopeUtf8.length > 0 && scopeUtf8.length <= 4096 &&
                    signatureDer != null && signatureDer.length > 0 && signatureDer.length <= 128,
                    "scope bounds");
            byte[] scope = scopeUtf8.clone();
            String host = fingerprint(targetHost);
            String operator = fingerprint(pinnedOperator);
            require(host.equals(fingerprint(resolverHost)) && !host.equals(operator),
                    "one host and separate operator required");
            Signature verifier = Signature.getInstance("SHA256withECDSA");
            verifier.initVerify(pinnedOperator);
            verifier.update(scope);
            require(verifier.verify(signatureDer.clone()), "bad signature");
            // Refuse nested or oversized shapes before the Android JSON parser.
            int objects = 0;
            for (byte ch : scope) {
                if (ch == '{') objects++;
                require(ch >= 33 && ch <= 126 && ch != '[' && ch != ']' && objects <= 3,
                        "noncanonical scope");
            }
            String raw = new String(scope, StandardCharsets.US_ASCII);
            JSONObject grant = new JSONObject(raw);
            JSONObject target = grant.getJSONObject("target");
            JSONObject resolver = grant.getJSONObject("resolver");
            long from = grant.getLong("notBeforeUtcMs");
            long until = grant.getLong("expiresAtUtcMs");
            String expected = "{\"expiresAtUtcMs\":" + until +
                    ",\"hostSpkiPin\":\"" + host + "\",\"notBeforeUtcMs\":" + from +
                    ",\"operatorSpkiPin\":\"" + operator + "\",\"resolver\":" + selection(resolver, true) +
                    ",\"schema\":\"" + SCHEMA + "\",\"target\":" + selection(target, false) + "}";
            require(raw.equals(expected), "exact signed scope required");
            live(from, until);
            String job = text(target, "job");
            String other = text(resolver, "job");
            require(!job.equals(other), "distinct jobs required");
            for (String id : new String[] {"requestSha256","checkpointSha256","modelRevision","selectorDigest"})
                require(!target.get(id).equals(resolver.get(id)), "aliased target and resolver");
            require(home(targetRoot, job).equals(home(resolverRoot, other)), "one host workspace required");
            reopen(target, false, targetRequest, targetSignature, targetProgress,
                    targetProgressSignature, targetHost, targetRoot, targetMaximum);
            live(from, until);
            reopen(resolver, true, resolverRequest, resolverSignature, resolverProgress,
                    resolverProgressSignature, resolverHost, resolverRoot, resolverMaximum);
            live(from, until);
            return new JSONObject().put("schema","asterion.initial-native-resolver-inspection/1")
                    .put("scopeSha256",hash(scope)).put("profile",target.get("profile"))
                    .put("job",job).put("modelRevision",target.get("modelRevision"))
                    .put("resolverJob",other).put("resolverRevision",resolver.get("modelRevision"))
                    .put("hostSpkiPin",host).put("operatorSpkiPin",operator)
                    .put("expiresAtUtcMs",until).put("executionGranted",false)
                    .put("packageCreated",false).put("qualityVerified",false)
                    .put("accepted",false).put("canonicalWrite",false)
                    .toString().getBytes(StandardCharsets.UTF_8);
        } catch (JSONException | GeneralSecurityException | LinkageError failure) {
            throw new IOException("E_PERMISSION: authenticated native resolver binding unavailable", failure);
        }
    }

    /**
     * Prepare an unpublished plan from two locally authenticated complete
     * journals. This distinct operator grant cannot be inferred from read-only
     * pairing. The caller must delete its temporary stream on any failure.
     * The result cannot be issued without separate Genesis verification.
     */
    public static byte[] lowerPairedStored(
            byte[] targetRequest, byte[] targetSignature, byte[] targetProgress,
            byte[] targetProgressSignature, PublicKey targetHost, File targetRoot, long targetMaximum,
            byte[] resolverRequest, byte[] resolverSignature, byte[] resolverProgress,
            byte[] resolverProgressSignature, PublicKey resolverHost, File resolverRoot, long resolverMaximum,
            byte[] scopeUtf8, byte[] signatureDer, PublicKey pinnedOperator, OutputStream privatePack)
            throws IOException {
        require(privatePack != null, "private disposable pack required");
        return paired(targetRequest, targetSignature, targetProgress, targetProgressSignature, targetHost, targetRoot,
                targetMaximum, resolverRequest, resolverSignature, resolverProgress, resolverProgressSignature,
                resolverHost, resolverRoot, resolverMaximum, scopeUtf8, signatureDer, pinnedOperator,
                privatePack, null, null, null);
    }

    /** Same-application initialization from real acquired state. The signed
     * purpose cannot be used for historical first-edition qualification,
     * canonical admission or empirical acceptance. No fabricated K06 witness. */
    public static byte[] lowerOperationalCreatorStored(
            byte[] targetRequest, byte[] targetSignature, byte[] targetProgress,
            byte[] targetProgressSignature, PublicKey targetHost, File targetRoot, long targetMaximum,
            byte[] resolverRequest, byte[] resolverSignature, byte[] resolverProgress,
            byte[] resolverProgressSignature, PublicKey resolverHost, File resolverRoot, long resolverMaximum,
            byte[] scopeUtf8, byte[] signatureDer, PublicKey pinnedOperator, OutputStream privatePack)
            throws IOException {
        require(privatePack != null, "private operational state sink required");
        require(scopeUtf8!=null&&scopeUtf8.length>0&&scopeUtf8.length<=288<<10,"bounded operational scope required");
        try { require(OPERATIONAL_CREATOR.equals(new JSONObject(new String(scopeUtf8,StandardCharsets.UTF_8)).getString("schema")),
            "explicit operational initialization purpose required"); }
        catch(JSONException failure){throw new IOException("E_SCHEMA: operational Creator scope",failure);}
        return paired(targetRequest,targetSignature,targetProgress,targetProgressSignature,targetHost,targetRoot,targetMaximum,
            resolverRequest,resolverSignature,resolverProgress,resolverProgressSignature,resolverHost,resolverRoot,resolverMaximum,
            scopeUtf8,signatureDer,pinnedOperator,privatePack,null,null,null);
    }

    /**
     * Independently reconstruct the exact privately lowered plan. The
     * independently enrolled operator must sign both immutable documents, in
     * addition to the purpose-scoped lowering permission. No pack bytes,
     * package key, execution grant or publication receipt can cross here.
     */
    public static byte[] verifyPairedStored(
            byte[] targetRequest, byte[] targetSignature, byte[] targetProgress,
            byte[] targetProgressSignature, PublicKey targetHost, File targetRoot, long targetMaximum,
            byte[] resolverRequest, byte[] resolverSignature, byte[] resolverProgress,
            byte[] resolverProgressSignature, PublicKey resolverHost, File resolverRoot, long resolverMaximum,
            byte[] scopeUtf8, byte[] signatureDer, PublicKey pinnedOperator,
            byte[] lineageUtf8, byte[] lineageSignature, byte[] planUtf8, byte[] planSignature)
            throws IOException {
        try {
            fingerprint(pinnedOperator);
            byte[] lineage = InitialAcquisition.checked(lineageUtf8, lineageSignature, 256 << 10, pinnedOperator);
            byte[] plan = InitialAcquisition.checked(planUtf8, planSignature, InitialAcquisition.planLimit(), pinnedOperator);
            return paired(targetRequest, targetSignature, targetProgress, targetProgressSignature, targetHost, targetRoot,
                    targetMaximum, resolverRequest, resolverSignature, resolverProgress, resolverProgressSignature,
                    resolverHost, resolverRoot, resolverMaximum, scopeUtf8, signatureDer, pinnedOperator,
                    null, lineage, plan, null);
        } catch (GeneralSecurityException failure) {
            throw new IOException("E_PERMISSION: authenticated paired Genesis verification unavailable", failure);
        }
    }

    /**
     * Prepare E09 only from a separately signed Creator scope. The scope
     * commits to the 15 ordered predecessors, the exact checker statement,
     * signature, key and frozen trial. No package is issued by this operation.
     * The caller must pin the observer independently of all inputs, reopen
     * each signed predecessor and discard the private pack on every failure.
     */
    public static byte[] lowerCreatorStored(
            byte[] targetRequest, byte[] targetSignature, byte[] targetProgress,
            byte[] targetProgressSignature, PublicKey targetHost, File targetRoot, long targetMaximum,
            byte[] resolverRequest, byte[] resolverSignature, byte[] resolverProgress,
            byte[] resolverProgressSignature, PublicKey resolverHost, File resolverRoot, long resolverMaximum,
            byte[] scopeUtf8, byte[] signatureDer, PublicKey pinnedOperator, byte[] gateUtf8,
            byte[] checkerUtf8, byte[] checkerSignature, PublicKey pinnedChecker, OutputStream privatePack)
            throws IOException {
        require(privatePack != null, "private disposable Creator pack required");
        byte[][] witness = creatorWitness(gateUtf8, checkerUtf8, checkerSignature, pinnedChecker,
                targetHost, pinnedOperator);
        return paired(targetRequest, targetSignature, targetProgress, targetProgressSignature, targetHost, targetRoot,
                targetMaximum, resolverRequest, resolverSignature, resolverProgress, resolverProgressSignature,
                resolverHost, resolverRoot, resolverMaximum, scopeUtf8, signatureDer, pinnedOperator,
                privatePack, null, null, witness);
    }

    /** Read-only replay. An operator-signed plan or a signed acquisition
     * cannot stand in for the enrolled observer's K06 measurement. */
    public static byte[] verifyCreatorStored(
            byte[] targetRequest, byte[] targetSignature, byte[] targetProgress,
            byte[] targetProgressSignature, PublicKey targetHost, File targetRoot, long targetMaximum,
            byte[] resolverRequest, byte[] resolverSignature, byte[] resolverProgress,
            byte[] resolverProgressSignature, PublicKey resolverHost, File resolverRoot, long resolverMaximum,
            byte[] scopeUtf8, byte[] signatureDer, PublicKey pinnedOperator, byte[] gateUtf8,
            byte[] checkerUtf8, byte[] checkerSignature, PublicKey pinnedChecker,
            byte[] lineageUtf8, byte[] lineageSignature, byte[] planUtf8, byte[] planSignature)
            throws IOException {
        byte[][] witness = creatorWitness(gateUtf8, checkerUtf8, checkerSignature, pinnedChecker,
                targetHost, pinnedOperator);
        try {
            byte[] lineage = InitialAcquisition.checked(lineageUtf8, lineageSignature, 256 << 10, pinnedOperator);
            byte[] plan = InitialAcquisition.checked(planUtf8, planSignature, InitialAcquisition.planLimit(), pinnedOperator);
            return paired(targetRequest, targetSignature, targetProgress, targetProgressSignature, targetHost, targetRoot,
                    targetMaximum, resolverRequest, resolverSignature, resolverProgress, resolverProgressSignature,
                    resolverHost, resolverRoot, resolverMaximum, scopeUtf8, signatureDer, pinnedOperator,
                    null, lineage, plan, witness);
        } catch (GeneralSecurityException failure) {
            throw new IOException("E_PERMISSION: authenticated Creator verification unavailable", failure);
        }
    }

    private static byte[][] creatorWitness(byte[] gate, byte[] statement, byte[] signature,
            PublicKey checker, PublicKey host, PublicKey operator) throws IOException {
        try {
            String pin = fingerprint(checker);
            require(!pin.equals(fingerprint(host)) && !pin.equals(fingerprint(operator)),
                    "independent Creator checker enrollment required");
            require(gate != null && gate.length > 0 && gate.length <= 256 << 10 &&
                    signature != null && signature.length > 0 && signature.length <= 128,
                    "Creator gate and signature bounds");
            byte[] proof = signature.clone();
            byte[] checked = InitialAcquisition.checked(statement, proof, 96 << 10, checker);
            byte[] spki = checker.getEncoded().clone();
            require(pin.equals(hash(spki)), "checker enrollment changed");
            return new byte[][] {gate.clone(), checked, proof, spki};
        } catch (GeneralSecurityException failure) {
            throw new IOException("E_PERMISSION: independently checked K06 required", failure);
        }
    }

    private static native byte[] creator0(byte[] targetRequest, byte[] targetProgress,
            byte[] targetPath, long targetMaximum, byte[] resolverRequest, byte[] resolverProgress,
            byte[] resolverPath, long resolverMaximum, byte[] scope, byte[] hostDigest, byte[] operatorDigest,
            OutputStream pack, byte[] lineage, byte[] plan, byte[][] witness) throws IOException;

    private static byte[] paired(
            byte[] targetRequest, byte[] targetSignature, byte[] targetProgress,
            byte[] targetProgressSignature, PublicKey targetHost, File targetRoot, long targetMaximum,
            byte[] resolverRequest, byte[] resolverSignature, byte[] resolverProgress,
            byte[] resolverProgressSignature, PublicKey resolverHost, File resolverRoot, long resolverMaximum,
            byte[] scopeUtf8, byte[] signatureDer, PublicKey pinnedOperator, OutputStream privatePack,
            byte[] verifiedLineage, byte[] verifiedPlan, byte[][] witness)
            throws IOException {
        try {
            require((verifiedLineage == null) == (verifiedPlan == null)
                    && (privatePack != null) == (verifiedLineage == null),
                    "exactly one paired Genesis mode required");
            String host = fingerprint(targetHost);
            String operator = fingerprint(pinnedOperator);
            require(host.equals(fingerprint(resolverHost)) && !host.equals(operator),
                    "one host and separate operator required");
            byte[] scope = InitialAcquisition.checked(scopeUtf8, signatureDer, 288 << 10, pinnedOperator);
            int objects = 0, arrays = 0;
            for (byte ch : scope) {
                if (ch == '{') objects++;
                if (ch == '[') arrays++;
                require(ch >= 33 && ch <= 126 && ch != '\\' && objects <= 3 && arrays <= 1, "noncanonical lowering scope");
            }
            String raw = new String(scope, StandardCharsets.US_ASCII);
            JSONObject grant = new JSONObject(raw);
            boolean operational=OPERATIONAL_CREATOR.equals(grant.getString("schema"));
            require(!operational || (witness==null&&verifiedLineage==null&&privatePack!=null),
                "operational initialization cannot issue an acceptance witness");
            JSONObject target = grant.getJSONObject("target");
            JSONObject resolver = grant.getJSONObject("resolver");
            require(witness != null || operational ? text(target,"profile").equals("E09") : text(target, "profile").matches("E0(?:[1-6]|8)"),
                    "unsupported paired target");
            String namespace = text(grant, "namespace");
            String job = text(target, "job");
            String other = text(resolver, "job");
            require(namespace.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
                    && !namespace.equals(job) && !namespace.equals(other) && !job.equals(other),
                    "distinct output and journal namespaces");
            for (String id : new String[] {"requestSha256","checkpointSha256","modelRevision","selectorDigest"})
                require(!target.get(id).equals(resolver.get(id)), "aliased target and resolver");
            long from = grant.getLong("notBeforeUtcMs");
            long until = grant.getLong("expiresAtUtcMs");
            long authorityEpoch = grant.getLong("authorityEpoch");
            long maximumSourceBytes = grant.getLong("maximumSourceBytes");
            require(authorityEpoch >= 0 && maximumSourceBytes > 0 && maximumSourceBytes <= 9_007_199_254_740_991L,
                    "exact bounded pack authority");
            JSONArray evaluation = grant.getJSONArray("heldOutSha256");
            require(evaluation.length() <= 4096, "bounded held-out set");
            StringBuilder held = new StringBuilder("[");
            String previous = "";
            for (int i = 0; i < evaluation.length(); ++i) {
                Object value = evaluation.get(i);
                require(value instanceof String && ((String)value).matches("[0-9a-f]{64}")
                        && !((String)value).matches("0{64}") && previous.compareTo((String)value) < 0,
                        "strictly sorted nonzero held-out digests");
                previous = (String)value;
                if (i != 0) held.append(',');
                held.append('"').append(previous).append('"');
            }
            held.append(']');
            String expected = "{\"authorityEpoch\":" + authorityEpoch +
                    (witness != null ? ",\"creatorGateSha256\":\"" + hash(witness[0]) + "\"" : "") +
                    ",\"expiresAtUtcMs\":" + until +
                    ",\"heldOutSha256\":" + held + ",\"hostSpkiPin\":\"" + host +
                    "\",\"maximumSourceBytes\":" + maximumSourceBytes + ",\"namespace\":\"" + namespace +
                    "\",\"notBeforeUtcMs\":" + from + ",\"operatorSpkiPin\":\"" + operator +
                    "\",\"resolver\":" + selection(resolver, true) + ",\"schema\":\"" + (witness != null ? CREATOR : operational ? OPERATIONAL_CREATOR : LOWERING) +
                    "\",\"target\":" + selection(target, false) + "}";
            require(raw.equals(expected), "exact signed lowering scope required");
            live(from, until);
            require(home(targetRoot, job).equals(home(resolverRoot, other)), "one host workspace required");
            require(targetMaximum >= 4L << 20 && targetMaximum <= 9_007_199_254_740_991L &&
                    resolverMaximum >= 4L << 20 && resolverMaximum <= 9_007_199_254_740_991L, "bounded dedicated journal storage");
            byte[] tr = InitialAcquisition.checked(targetRequest, targetSignature, InitialAcquisition.requestLimit(), targetHost);
            byte[] tp = InitialAcquisition.checked(targetProgress, targetProgressSignature, InitialAcquisition.progressLimit(), targetHost);
            byte[] rr = InitialAcquisition.checked(resolverRequest, resolverSignature, InitialAcquisition.requestLimit(), resolverHost);
            byte[] rp = InitialAcquisition.checked(resolverProgress, resolverProgressSignature, InitialAcquisition.progressLimit(), resolverHost);
            byte[] hostDigest = MessageDigest.getInstance("SHA-256").digest(targetHost.getEncoded());
            byte[] operatorDigest = MessageDigest.getInstance("SHA-256").digest(pinnedOperator.getEncoded());
            System.loadLibrary("asterion_store");
            byte[] targetPath = targetRoot.getPath().getBytes(StandardCharsets.UTF_8);
            byte[] resolverPath = resolverRoot.getPath().getBytes(StandardCharsets.UTF_8);
            if (witness != null)
                return creator0(tr, tp, targetPath, targetMaximum, rr, rp, resolverPath, resolverMaximum,
                        scope, hostDigest, operatorDigest, privatePack, verifiedLineage, verifiedPlan, witness);
            if (privatePack != null)
                return lower0(tr, tp, targetPath, targetMaximum, rr, rp, resolverPath, resolverMaximum,
                        scope, hostDigest, operatorDigest, privatePack);
            return verify0(tr, tp, targetPath, targetMaximum, rr, rp, resolverPath, resolverMaximum,
                    scope, hostDigest, operatorDigest, verifiedLineage, verifiedPlan);
        } catch (JSONException | GeneralSecurityException | LinkageError failure) {
            throw new IOException("E_PERMISSION: authenticated paired private lowering unavailable", failure);
        }
    }

    private static native byte[] lower0(byte[] targetRequest, byte[] targetProgress,
            byte[] targetPath, long targetMaximum, byte[] resolverRequest, byte[] resolverProgress,
            byte[] resolverPath, long resolverMaximum, byte[] scope, byte[] hostDigest,
            byte[] operatorDigest, OutputStream privatePack) throws IOException;

    private static native byte[] verify0(byte[] targetRequest, byte[] targetProgress,
            byte[] targetPath, long targetMaximum, byte[] resolverRequest, byte[] resolverProgress,
            byte[] resolverPath, long resolverMaximum, byte[] scope, byte[] hostDigest,
            byte[] operatorDigest, byte[] lineage, byte[] plan) throws IOException;
}
