// Host-only regression. Two fresh synthetic V2 journals in ONE disposable
// private root, not imported models, user evidence, file signing or a grant.
// The keys die with this process. No package is produced or qualified.
import java.io.File;
import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.asterion.runtime.InitialAcquisition;
import org.asterion.runtime.InitialResolverBinding;
import org.json.JSONArray;
import org.json.JSONObject;

public final class InitialResolverBindingSmoke {
    private static final long LIMIT = 512L << 20;
    private static final String[] PINS = {"approvalBinding", "checkpointSha256", "job",
            "modelRevision", "profile", "requestSha256", "selectorDigest"};
    private final KeyPair enrollment, operator, foreign;
    private final Job target, resolver;
    private int denied;

    private static void require(boolean valid) {
        if (!valid) throw new AssertionError();
    }
    private interface Attempt { void run() throws Exception; }
    private void refuse(String description, Attempt test) throws Exception {
        try {
            test.run();
            throw new AssertionError("Unexpected permission: " + description);
        } catch (IOException expected) {
            denied++;
            System.out.println("Refused " + description + ": " + expected.getMessage());
        }
    }
    private static byte[] utf8(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    private static JSONObject json(byte[] raw) { return new JSONObject(new String(raw, StandardCharsets.UTF_8)); }
    private static byte[] sign(KeyPair who, byte[] raw) throws Exception {
        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(who.getPrivate());
        signer.update(raw);
        return signer.sign();
    }
    private static String hash(byte[] bytes) throws Exception {
        StringBuilder text = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes))
            text.append(String.format("%02x", b & 255));
        return text.toString();
    }

    private final class Job {
        final File spans;
        final byte[] request, signature, progress, progressSignature, registry;
        final JSONObject row;
        Job(File root, String profile) throws Exception {
            spans = root.getCanonicalFile();
            Path parent = spans.getParentFile().toPath();
            require(!Files.exists(parent.resolve("progress.json")));
            File[] files = spans.listFiles();
            require(files != null && files.length > 0);
            for (File f : files) require(f.getName().matches("sample-[0-9a-f]{64}\\.json"));
            request = Files.readAllBytes(parent.resolve("request.json"));
            require(json(request).getString("profile").equals(profile));
            signature = sign(enrollment, request);
            byte[] raw = null, signed = null;
            for (int step=4; step<=16; step+=4) {
                raw = InitialAcquisition.advanceStored(request, signature, raw, signed,
                        enrollment.getPublic(), spans, LIMIT);
                signed = sign(enrollment, raw);
                require(json(raw).getJSONObject("checkpoint").getInt("step") == step);
            }
            progress = raw;
            progressSignature = signed;
            registry = inspect(progress);
            row = json(registry);
            require(row.getString("profile").equals(profile));
            require(row.getString("checkpointSha256").equals(hash(progress)));
            require(row.getString("requestSha256").equals(hash(request)));
            require(Arrays.equals(registry, inspect(progress)));
        }
        byte[] inspect(byte[] proof) throws Exception {
            return InitialAcquisition.inspectFirstStored(request, signature, proof,
                    sign(enrollment,proof), enrollment.getPublic(), spans, LIMIT);
        }
        // Pin both bytes and mutation times of every source page, parameter
        // and optimizer span. Replacing with identical content is still a write.
        Map<String,String> snapshot() throws Exception {
            Map<String,String> result = new TreeMap<>();
            Path root = spans.getParentFile().toPath();
            try (Stream<Path> paths = Files.walk(root)) {
                for (Path path : (Iterable<Path>)paths::iterator) {
                    if (!Files.isRegularFile(path)) continue;
                    BasicFileAttributes a = Files.readAttributes(path, BasicFileAttributes.class);
                    result.put(root.relativize(path).toString(), hash(Files.readAllBytes(path))
                            + ":" + a.lastModifiedTime() + ":" + a.fileKey());
                }
            }
            return result;
        }
        String pin() {
            StringBuilder out = new StringBuilder("{");
            for (String name : PINS) {
                if (out.length()>1) out.append(',');
                out.append('"').append(name).append("\":\"").append(row.getString(name)).append('"');
            }
            return out.append('}').toString();
        }
    }

    private InitialResolverBindingSmoke(File left, File right, String profile) throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
        gen.initialize(new ECGenParameterSpec("secp256r1"));
        enrollment = gen.generateKeyPair();
        operator = gen.generateKeyPair();
        foreign = gen.generateKeyPair();
        target = new Job(left,profile);
        resolver = new Job(right,"E07");
    }

    private String scope(long start, long end) throws Exception {
        return "{\"expiresAtUtcMs\":" + end +
            ",\"hostSpkiPin\":\"" + hash(enrollment.getPublic().getEncoded()) +
            "\",\"notBeforeUtcMs\":" + start +
            ",\"operatorSpkiPin\":\"" + hash(operator.getPublic().getEncoded()) +
            "\",\"resolver\":" + resolver.pin() +
            ",\"schema\":\"asterion.initial-native-resolver-pair/1\",\"target\":" + target.pin() + "}";
    }
    private byte[] inspect(String scope, KeyPair signer, KeyPair source, KeyPair reviewer) throws Exception {
        return InitialResolverBinding.inspectPairedStored(
            target.request,target.signature,target.progress,target.progressSignature,
            enrollment.getPublic(),target.spans,LIMIT,
            resolver.request,resolver.signature,resolver.progress,resolver.progressSignature,
            source.getPublic(),resolver.spans,LIMIT,utf8(scope),sign(signer,utf8(scope)),reviewer.getPublic());
    }
    private byte[] inspect(String scope) throws Exception {
        return inspect(scope,operator,enrollment,operator);
    }

    private String lowering(long from, long until, String output, long ceiling, String held) throws Exception {
        return "{\"authorityEpoch\":1,\"expiresAtUtcMs\":" + until +
            ",\"heldOutSha256\":" + held + ",\"hostSpkiPin\":\"" + hash(enrollment.getPublic().getEncoded()) +
            "\",\"maximumSourceBytes\":" + ceiling + ",\"namespace\":\"" + output +
            "\",\"notBeforeUtcMs\":" + from +
            ",\"operatorSpkiPin\":\"" + hash(operator.getPublic().getEncoded()) +
            "\",\"resolver\":" + resolver.pin() +
            ",\"schema\":\"asterion.initial-native-genesis-pair-lowering/1\",\"target\":" + target.pin() + "}";
    }

    private byte[] lower(String scope, KeyPair signer, ByteArrayOutputStream pack) throws Exception {
        return InitialResolverBinding.lowerPairedStored(
            target.request,target.signature,target.progress,target.progressSignature,
            enrollment.getPublic(),target.spans,LIMIT,
            resolver.request,resolver.signature,resolver.progress,resolver.progressSignature,
            enrollment.getPublic(),resolver.spans,LIMIT,
            utf8(scope),sign(signer,utf8(scope)),operator.getPublic(),pack);
    }

    private byte[] verifyPair(String scope, JSONObject lineage, byte[] plan, KeyPair planSigner) throws Exception {
        byte[] raw = utf8(scope);
        byte[] statement = utf8(lineage.toString());
        return InitialResolverBinding.verifyPairedStored(
            target.request,target.signature,target.progress,target.progressSignature,
            enrollment.getPublic(),target.spans,LIMIT,
            resolver.request,resolver.signature,resolver.progress,resolver.progressSignature,
            enrollment.getPublic(),resolver.spans,LIMIT,
            raw,sign(operator,raw),operator.getPublic(),statement,sign(operator,statement),
            plan,sign(planSigner,plan));
    }

    // Structural fixtures only. The Nexus first-edition path still reopens
    // the real signed predecessor files; these identifiers are not approvals.
    private JSONObject lineage(String scope, byte[] plan) throws Exception {
        JSONObject statement = new JSONObject().put("schema","asterion.initial-native-genesis-lineage/1");
        for (String key : PINS) statement.put(key,target.row.get(key));
        JSONObject grant = new JSONObject(scope);
        statement.put("signerSha256",target.row.getString("signerSha256"));
        statement.put("namespace",grant.getString("namespace")).put("operatorSpkiPin",grant.getString("operatorSpkiPin"));
        statement.put("planSha256",hash(plan)).put("preCreator",JSONObject.NULL).put("heldOutSha256",grant.getJSONArray("heldOutSha256"));
        String[] names = {"K01","K02","K03","K04","K05","K06","K07","E01","E02","E03","E04","E05","E06","E07","E08"};
        int n = 6 + Integer.parseInt(target.row.getString("profile").substring(1));
        JSONArray chain = new JSONArray();
        for (int i=0;i<n;++i) {
            String profile = names[i];
            JSONObject predecessor = new JSONObject().put("profile",profile).put("namespace",
                String.format(java.util.Locale.ROOT,"a1b184b8-4e16-44a7-a7fe-%012d",i+1));
            for (String name : new String[] {"revision","manifestChunk","closureDigest","candidateSha256"})
                predecessor.put(name,hash(utf8("fixture/"+profile+"/"+name)));
            chain.put(predecessor);
        }
        return statement.put("predecessors",chain);
    }

    private void runLowering(Path output, boolean proveVerification) throws Exception {
        Map<String,String> before = target.snapshot(), other = resolver.snapshot();
        long now = System.currentTimeMillis();
        String identity = "4e4cb4d3-e54f-4728-bd8e-0817b8b95860";
        long ceiling = 128L << 20;
        String grant = lowering(now-1000,now+600000,identity,ceiling,"[]");
        ByteArrayOutputStream pack = new ByteArrayOutputStream();
        refuse("read-only pairing as lowering authorization", () -> lower(scope(now-1000,now+600000),operator,pack));
        refuse("foreign lowering signature", () -> lower(grant,foreign,pack));
        refuse("expired lowering authorization", () -> lower(lowering(now-2000,now-1000,identity,ceiling,"[]"),operator,pack));
        refuse("existing job as output namespace", () -> lower(grant.replace(identity,target.row.getString("job")),operator,pack));
        for (Job job : new Job[] {target,resolver}) {
            String observed = job.row.getJSONObject("manifest").getJSONArray("evidence_roots").getString(0);
            String jsonHeld = "[\"" + observed + "\"]";
            refuse("held-out original overlaps " + job.row.getString("profile"),
                   () -> lower(lowering(now-1000,now+600000,identity,ceiling,jsonHeld),operator,pack));
        }
        require(pack.size()==0);
        refuse("insufficient exact packed-source budget", () -> lower(lowering(now-1000,now+600000,identity,1,"[]"),operator,pack));
        pack.reset();
        byte[] raw = lower(grant,operator,pack);
        JSONObject plan = json(raw);
        require(plan.getString("profile").equals(target.row.getString("profile")));
        require(plan.getString("namespace").equals(identity));
        require(plan.getLong("authorityEpoch")==1 && pack.size()>0);
        Files.write(output.resolve("plan.json"),raw);
        Files.write(output.resolve("chunks.bin"),pack.toByteArray());
        Files.write(output.resolve("target.json"),target.registry);
        Files.write(output.resolve("resolver.json"),resolver.registry);
        Files.write(output.resolve("scope.json"),utf8(grant));
        if (proveVerification) {
            JSONObject statement = lineage(grant,raw);
            byte[] receipt = verifyPair(grant,statement,raw,operator);
            JSONObject checked = json(receipt);
            require(checked.getString("schema").equals("asterion.initial-native-genesis-pair-verification/1"));
            require(checked.getString("scopeSha256").equals(hash(utf8(grant))));
            require(checked.getString("lineageSha256").equals(hash(utf8(statement.toString()))));
            require(checked.getString("planSha256").equals(hash(raw)));
            require(checked.getString("resolverRevision").equals(resolver.row.getString("modelRevision")));
            require(checked.getBoolean("verified") && checked.getBoolean("productionSourceBound"));
            for (String flag : new String[] {"packageCreated","accepted","qualityVerified","canonicalWrite"})
                require(Boolean.FALSE.equals(checked.get(flag)));
            refuse("foreign plan signer", () -> verifyPair(grant,statement,raw,foreign));
            JSONObject shorter = lineage(grant,raw);
            shorter.getJSONArray("predecessors").remove(0);
            refuse("missing predecessor", () -> verifyPair(grant,shorter,raw,operator));
            JSONObject changedHeld = lineage(grant,raw).put("heldOutSha256",
                new JSONArray().put(hash(utf8("other held-out sample"))));
            refuse("lineage changes held-out set", () -> verifyPair(grant,changedHeld,raw,operator));
            byte[] changed = utf8(json(raw).put("authorityEpoch",2).toString());
            refuse("re-signed altered plan", () -> verifyPair(grant,lineage(grant,changed),changed,operator));
            String later = lowering(now-1000,now+600001,identity,ceiling,"[]");
            refuse("different still-live paired scope", () -> verifyPair(later,lineage(later,raw),raw,operator));
            Files.write(output.resolve("verified.json"),receipt);
            System.out.println("PASS: exact independently signed paired lineage and plan replay; not issued");
        }
        require(before.equals(target.snapshot()) && other.equals(resolver.snapshot()));
        System.out.println("PASS: " + target.row.getString("profile") + " paired private lowering, " +
            denied + " refusals; both V2 journals immutable; not issued");
    }

    private void rejectStages() throws Exception {
        for (String defect : new String[] {"duplicate", "omitted", "foreign"}) {
            JSONObject progress = json(resolver.progress);
            JSONObject rows = progress.getJSONObject("checkpoint").getJSONObject("parameters");
            JSONArray selected = null;
            for (String key : rows.keySet()) {
                JSONArray list = rows.getJSONObject(key).getJSONObject("acquisition").getJSONArray("objectives");
                if (list.length() >= 2) { selected = list; break; }
            }
            require(selected != null);
            if ("duplicate".equals(defect)) selected.put(selected.getString(0));
            if ("omitted".equals(defect)) selected.remove(0);
            if ("foreign".equals(defect)) selected.put(0, hash(utf8("foreign-acquisition-objective")));
            refuse("re-signed " + defect + " multi-stage proof", () -> resolver.inspect(utf8(progress.toString())));
        }
        for (String key : new String[] {"program", "samples", "recipe"}) {
            JSONObject progress = json(resolver.progress);
            progress.getJSONObject("checkpoint").put(key, hash(utf8("foreign-" + key)));
            refuse("substituted " + key, () -> resolver.inspect(utf8(progress.toString())));
        }
        JSONObject cursor = json(resolver.progress);
        cursor.getJSONObject("checkpoint").getJSONObject("cursors").remove("stage-0");
        refuse("omitted cursor", () -> resolver.inspect(utf8(cursor.toString())));
    }

    private void run() throws Exception {
        Map<String,String> before = resolver.snapshot();
        Map<String,String> primary = target.snapshot();
        long now = System.currentTimeMillis();
        String grant = scope(now-60000,now+600000);
        JSONObject verified = json(inspect(grant));
        require(verified.getString("schema").equals("asterion.initial-native-resolver-inspection/1"));
        require(verified.getString("scopeSha256").equals(hash(utf8(grant))));
        require(verified.getString("modelRevision").equals(target.row.getString("modelRevision")));
        require(verified.getString("resolverRevision").equals(resolver.row.getString("modelRevision")));
        require(verified.getString("resolverJob").equals(resolver.row.getString("job")));
        require(verified.getString("job").equals(target.row.getString("job")));
        for (String key : new String[]{"qualityVerified","accepted","executionGranted","canonicalWrite","packageCreated"})
            require(Boolean.FALSE.equals(verified.get(key)));
        rejectStages();
        refuse("wrong host", () -> inspect(grant,operator,foreign,operator));
        refuse("foreign signature", () -> inspect(grant,foreign,enrollment,operator));
        refuse("enrollment cannot issue", () -> inspect(grant,enrollment,enrollment,enrollment));
        refuse("self-contained approval field", () -> inspect("{\"accept\":true," + grant.substring(1)));
        refuse("duplicate grant key", () -> inspect("{\"notBeforeUtcMs\":1," + grant.substring(1)));
        refuse("expired", () -> inspect(scope(now-120000,now-60000)));
        refuse("not yet valid", () -> inspect(scope(now+600000,now+1200000)));
        refuse("wrong source profile", () -> inspect(grant.replace("\"E07\"","\"E08\"")));
        refuse("circular resolver", () -> inspect(grant.replace(target.pin(),resolver.pin())));
        for (String key : new String[]{"checkpointSha256","requestSha256","approvalBinding","modelRevision","selectorDigest"}) {
            String actual = resolver.row.getString(key);
            String altered = grant.replace(resolver.pin(),resolver.pin().replace(actual,hash(utf8("other-"+key))));
            refuse("re-signed wrong resolver " + key, () -> inspect(altered));
        }
        String replay = grant.replace(target.row.getString("job"),resolver.row.getString("job"));
        refuse("same job", () -> inspect(replay));
        require(Arrays.equals(resolver.registry,resolver.inspect(resolver.progress)));
        require(Arrays.equals(target.registry,target.inspect(target.progress)));
        inspect(grant);
        require(before.equals(resolver.snapshot()));
        require(primary.equals(target.snapshot()));
        System.out.println("PASS: E05 + E07 acquired synthetic journals, " + denied +
                " refusals, immutable E07/E05 files " + before.size() + "/" + primary.size());
    }

    // Structural K06/G11/D23 gate probe, NOT an instrument measurement,
    // a signed predecessor or a Creator file. Never persist a reusable grant.
    private static String hex(byte[] raw) {
        StringBuilder text = new StringBuilder();
        for (byte b : raw) text.append(String.format("%02x", b & 255));
        return text.toString();
    }

    private final class CreatorProof {
        final JSONObject gate;
        final byte[] checked, sig;
        final KeyPair observer;

        CreatorProof(String ordinary, KeyPair observer, String trial) throws Exception {
            this.observer = observer;
            JSONObject unsigned = lineage(ordinary,new byte[0]);
            JSONArray rows = unsigned.getJSONArray("predecessors");
            String[] metrics = {"analytic_mechanisms","honest_entry_status","D23/seed_tip_endpoint_metres",
                                "D23/seed_tip_endpoint_velocity_metres_per_second"};
            JSONObject instruments = new JSONObject(), observed = new JSONObject();
            for (int i=0;i<metrics.length;++i) {
                String metric = metrics[i], owner = "synthetic-only-" + i;
                String identity = i<2 ? "G11/D23/K06/" + metric : metric;
                instruments.put(metric,new JSONObject().put("owner",owner).put("revision",hash(utf8(owner)))
                    .put("identity",identity).put("kind","exact"));
                observed.put(metric,new JSONObject().put("owner",owner).put("revision",hash(utf8(owner)))
                    .put("inputDigest",hash(utf8(metric))).put("receipt","structural fixture only " + i));
            }
            JSONObject frozen = new JSONObject().put("profile","K06").put("gate","G11")
                .put("fixtures",new JSONArray().put("D23")).put("identity","synthetic-only")
                .put("requestDigest",trial).put("truthDigest",hash(utf8("fixture/absent-truth")))
                .put("workedEquations",new JSONArray().put(metrics[2]).put(metrics[3])).put("instruments",instruments);
            JSONObject observation = new JSONObject().put("task",frozen.get("identity"))
                .put("requestDigest",trial).put("truthDigest",frozen.get("truthDigest"))
                .put("observedSeedDigest",hash(utf8("fixture/absent-output"))).put("instruments",observed);
            checked = utf8(new JSONObject().put("schema","nexus.pre-creator-observation/1")
                .put("creatorNamespace",unsigned.get("namespace")).put("seed",rows.get(5))
                .put("seedObservation",observation).toString());
            sig = sign(observer,checked);
            JSONObject proof = new JSONObject().put("signed",new String(checked,StandardCharsets.UTF_8))
                .put("signatureDerHex",hex(sig)).put("checkerSpkiHex",hex(observer.getPublic().getEncoded()))
                .put("frozen",frozen);
            gate = new JSONObject().put("schema","asterion.initial-native-pre-creator-gate/1")
                .put("predecessors",rows).put("preCreator",proof);
        }

        String scope(String ordinary) throws Exception {
            return ordinary.replace("\"expiresAtUtcMs\":",
                "\"creatorGateSha256\":\"" + hash(utf8(gate.toString())) + "\",\"expiresAtUtcMs\":")
                .replace("genesis-pair-lowering","genesis-creator-lowering");
        }

        byte[] lowerWith(String scope, KeyPair checker, ByteArrayOutputStream pack) throws Exception {
            return InitialResolverBinding.lowerCreatorStored(
                target.request,target.signature,target.progress,target.progressSignature,
                enrollment.getPublic(),target.spans,LIMIT,
                resolver.request,resolver.signature,resolver.progress,resolver.progressSignature,
                enrollment.getPublic(),resolver.spans,LIMIT,
                utf8(scope),sign(operator,utf8(scope)),operator.getPublic(),utf8(gate.toString()),
                checked,sig,checker.getPublic(),pack);
        }

        JSONObject review(String scope, byte[] plan) throws Exception {
            return lineage(scope,plan).put("preCreator",gate.get("preCreator"))
                .put("predecessors",gate.get("predecessors"));
        }

        byte[] verify(String scope, JSONObject review, byte[] plan) throws Exception {
            byte[] raw = utf8(review.toString());
            return InitialResolverBinding.verifyCreatorStored(
                target.request,target.signature,target.progress,target.progressSignature,
                enrollment.getPublic(),target.spans,LIMIT,
                resolver.request,resolver.signature,resolver.progress,resolver.progressSignature,
                enrollment.getPublic(),resolver.spans,LIMIT,
                utf8(scope),sign(operator,utf8(scope)),operator.getPublic(),utf8(gate.toString()),
                checked,sig,observer.getPublic(),raw,sign(operator,raw),plan,sign(operator,plan));
        }
    }

    private void runCreator(Path output, String[] alteredJobs) throws Exception {
        String[] errors = {"substituted Creator target", "substituted Creator induction supervision",
                           "Creator raw source SHA256 differs", "wrong literal E09 text"};
        require(alteredJobs.length == errors.length);
        for (int i=0;i<alteredJobs.length;++i) {
            try {
                new Job(new File(alteredJobs[i]),"E09");
                throw new AssertionError("Re-signed substituted Creator observation was accepted");
            } catch (IOException expected) {
                if (!expected.getMessage().contains(errors[i])) throw expected;
                denied++;
                System.out.println("Refused re-signed source substitution: " + expected.getMessage());
            }
        }
        Map<String,String> before = target.snapshot(), other = resolver.snapshot();
        long now = System.currentTimeMillis();
        String ordinary = lowering(now-1000,now+600000,"4e4cb4d3-e54f-4728-bd8e-0817b8b95860",128L<<20,"[]");
        String trial = hash(utf8("fixture/absent-request"));
        CreatorProof proof = new CreatorProof(ordinary,foreign,trial);
        String scope = proof.scope(ordinary);
        ByteArrayOutputStream pack = new ByteArrayOutputStream();
        refuse("ordinary paired E09 grant", () -> lower(ordinary,operator,pack));
        refuse("ordinary paired scope with gate", () -> proof.lowerWith(ordinary,foreign,pack));
        for (KeyPair key : new KeyPair[] {enrollment,operator}) {
            CreatorProof same = new CreatorProof(ordinary,key,trial);
            refuse("non-independent observer", () -> same.lowerWith(same.scope(ordinary),key,pack));
            refuse("untrusted observer", () -> same.lowerWith(same.scope(ordinary),foreign,pack));
        }
        CreatorProof changed = new CreatorProof(ordinary,foreign,trial);
        changed.gate.getJSONArray("predecessors").remove(0);
        refuse("altered gate bytes", () -> changed.lowerWith(scope,foreign,pack));
        refuse("re-signed missing predecessor", () -> changed.lowerWith(changed.scope(ordinary),foreign,pack));
        CreatorProof wrongSeed = new CreatorProof(ordinary,foreign,trial);
        wrongSeed.gate.getJSONArray("predecessors").getJSONObject(5).put("revision",hash(utf8("other")));
        refuse("stale K06 seed", () -> wrongSeed.lowerWith(wrongSeed.scope(ordinary),foreign,pack));
        CreatorProof partial = new CreatorProof(ordinary,foreign,trial);
        partial.gate.getJSONObject("preCreator").getJSONObject("frozen").getJSONArray("workedEquations").remove(0);
        refuse("partial K06 instrument set", () -> partial.lowerWith(partial.scope(ordinary),foreign,pack));
        CreatorProof mismatch = new CreatorProof(ordinary,foreign,trial);
        JSONObject embedded = mismatch.gate.getJSONObject("preCreator");
        embedded.put("signed"," " + embedded.getString("signed"));
        refuse("detached statement mismatch", () -> mismatch.lowerWith(mismatch.scope(ordinary),foreign,pack));
        for (Job job : new Job[] {target,resolver}) {
            String origin = json(job.request).getJSONObject("authority").getJSONArray("originals").getString(0);
            String page = json(job.request).getJSONArray("samples").getJSONObject(0).getString("sampleSha256");
            for (String overlap : new String[]{origin, page}) {
                CreatorProof polluted = new CreatorProof(ordinary,foreign,overlap);
                refuse("evaluation overlap with " + job.row.getString("profile"),
                    () -> polluted.lowerWith(polluted.scope(ordinary),foreign,pack));
            }
        }
        require(pack.size()==0);
        byte[] raw = proof.lowerWith(scope,foreign,pack);
        JSONObject plan = json(raw);
        require(plan.getString("profile").equals("E09") && pack.size()>0);
        require(plan.getString("seedObservationSha256").equals(hash(proof.checked)));
        JSONObject lineage = proof.review(scope,raw);
        JSONObject receipt = json(proof.verify(scope,lineage,raw));
        require(receipt.getBoolean("verified") && receipt.getBoolean("productionSourceBound"));
        require(receipt.getString("scopeSha256").equals(hash(utf8(scope))));
        require(receipt.getString("lineageSha256").equals(hash(utf8(lineage.toString()))));
        require(receipt.getString("planSha256").equals(hash(raw)));
        for (String key : new String[]{"packageCreated","accepted","qualityVerified","canonicalWrite"})
            require(Boolean.FALSE.equals(receipt.get(key)));
        JSONObject otherChain = new JSONObject(lineage.toString());
        otherChain.getJSONArray("predecessors").getJSONObject(14).put("revision",hash(utf8("other E08")));
        refuse("re-signed changed E08 predecessor", () -> proof.verify(scope,otherChain,raw));
        JSONObject stripped = new JSONObject(lineage.toString()).put("preCreator",JSONObject.NULL);
        refuse("re-signed missing Creator evidence", () -> proof.verify(scope,stripped,raw));
        byte[] stale = utf8(new String(raw,StandardCharsets.UTF_8) + " ");
        refuse("re-signed changed plan bytes", () -> proof.verify(scope,proof.review(scope,stale),stale));
        require(before.equals(target.snapshot()) && other.equals(resolver.snapshot()));
        Files.write(output.resolve("plan.json"),raw);
        Files.write(output.resolve("chunks.bin"),pack.toByteArray());
        Files.write(output.resolve("scope.json"),utf8(scope));
        Files.write(output.resolve("target.json"),target.registry);
        Files.write(output.resolve("resolver.json"),resolver.registry);
        System.out.println("PASS: E09 and E07 synthetic private plan replay, " + denied +
            " refusals, immutable journals. No actual K06 measurement, E09 file, qualification or publication.");
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 8 && "--synthetic-creator".equals(args[0])) {
            File output = new File(args[3]).getCanonicalFile();
            require(output.isDirectory() && output.list().length==0);
            new InitialResolverBindingSmoke(new File(args[1]), new File(args[2]), "E09")
                .runCreator(output.toPath(), Arrays.copyOfRange(args,4,8));
            return;
        }
        if ((args.length == 4 || args.length == 5) &&
                ("--synthetic-lower".equals(args[0]) || "--synthetic-verify".equals(args[0]))) {
            File output = new File(args[3]).getCanonicalFile();
            require(output.isDirectory() && output.list().length==0);
            String profile = args.length == 5 ? args[4] : "E05";
            require(profile.matches("E0(?:[1-6]|8)"));
            new InitialResolverBindingSmoke(new File(args[1]), new File(args[2]), profile)
                .runLowering(output.toPath(), "--synthetic-verify".equals(args[0]));
            return;
        }
        if (args.length != 3 || !"--synthetic".equals(args[0]))
            throw new IllegalArgumentException("Expected --synthetic <fresh-E05-spans> <fresh-E07-spans>");
        new InitialResolverBindingSmoke(new File(args[1]), new File(args[2]),"E05").run();
    }
}
