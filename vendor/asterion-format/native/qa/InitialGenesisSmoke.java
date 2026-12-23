// Host integration check. Run only on a fresh synthetic test journal in a
// disposable directory, never a real enrollment, user study or application.
// JDK 8+ and org.json on host classpath. Keys are ephemeral and unexported.
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.UUID;
import org.asterion.runtime.InitialAcquisition;
import org.json.JSONArray;
import org.json.JSONObject;

public final class InitialGenesisSmoke {
    private static final long LIMIT = 512L << 20;
    private static final String[] PREVIOUS = {
        "K01", "K02", "K03", "K04", "K05", "K06", "K07",
        "E01", "E02", "E03", "E04", "E05", "E06"
    };
    private final String namespace = UUID.randomUUID().toString();
    private final KeyPair enrollment;
    private final KeyPair operator;
    private final File spans;
    private final Path root;
    private final byte[] request;
    private final byte[] signature;
    private byte[] progress;
    private byte[] progressSignature;

    private InitialGenesisSmoke(File directory) throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
        gen.initialize(new ECGenParameterSpec("secp256r1"));
        enrollment = gen.generateKeyPair();
        operator = gen.generateKeyPair();
        spans = directory.getCanonicalFile();
        root = spans.getParentFile().toPath();
        request = Files.readAllBytes(root.resolve("request.json"));
        signature = sign(enrollment, request);
        check(!Files.exists(root.resolve("progress.json")));
        File[] children = spans.listFiles();
        check(children != null && children.length > 0);
        for (File f : children) check(f.getName().matches("sample-[0-9a-f]{64}\\.json"));
    }

    private static JSONObject json(byte[] raw) {
        return new JSONObject(new String(raw, StandardCharsets.UTF_8));
    }
    private static byte[] utf8(Object v) {
        return v.toString().getBytes(StandardCharsets.UTF_8);
    }
    private static byte[] sign(KeyPair key, byte[] raw) throws Exception {
        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(key.getPrivate());
        signer.update(raw);
        return signer.sign();
    }
    private static String hash(byte[] bytes) throws Exception {
        StringBuilder text = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes))
            text.append(String.format("%02x", b & 255));
        return text.toString();
    }
    private static void check(boolean value) {
        if (!value) throw new AssertionError();
    }
    private interface Attempt { void execute() throws Exception; }
    private static void refused(String name, Attempt attempt) throws Exception {
        try {
            attempt.execute();
            throw new AssertionError("Unexpected success: " + name);
        } catch (IOException expected) {
            System.out.println("Refused " + name + ": " + expected.getMessage());
        }
    }

    private byte[] inspect() throws IOException {
        return InitialAcquisition.inspectFirstStored(request, signature, progress,
            progressSignature, enrollment.getPublic(), spans, LIMIT);
    }
    private byte[] lower(OutputStream sink, long cap) throws IOException {
        return InitialAcquisition.lowerFirstStored(request, signature, progress,
            progressSignature, enrollment.getPublic(), spans, LIMIT, namespace, 1, cap, null, sink);
    }
    private byte[] verify(JSONObject scope, byte[] plan) throws Exception {
        byte[] raw = utf8(scope);
        return InitialAcquisition.verifyFirstStored(request, signature, progress,
            progressSignature, enrollment.getPublic(), spans, LIMIT, raw, sign(operator, raw),
            plan, sign(operator, plan), operator.getPublic(), null, null, null);
    }

    // Neutral engineering rows for exercising the detached signature scope.
    // These are NOT enrolled predecessors, held-out judgments, or acceptance.
    private JSONObject lineage(JSONObject row, byte[] plan) throws Exception {
        JSONObject scope = new JSONObject().put("schema","asterion.initial-native-genesis-lineage/1")
            .put("namespace",namespace).put("planSha256",hash(plan))
            .put("operatorSpkiPin",hash(operator.getPublic().getEncoded()))
            .put("heldOutSha256",new JSONArray().put(hash(utf8("separate-test"))))
            .put("preCreator",JSONObject.NULL);
        for (String name : new String[] {"job", "profile", "requestSha256", "checkpointSha256",
                "signerSha256", "approvalBinding", "selectorDigest", "modelRevision"})
            scope.put(name, row.getString(name));
        JSONArray previous = new JSONArray();
        for (String id : PREVIOUS) {
            JSONObject prior = new JSONObject().put("profile",id)
                .put("namespace",UUID.randomUUID().toString());
            for (String field : new String[] {"revision","manifestChunk","closureDigest","candidateSha256"})
                prior.put(field,hash(utf8(id + "/" + field)));
            previous.put(prior);
        }
        return scope.put("predecessors",previous);
    }

    private void run() throws Exception {
        for (int step=4; step<=16; step+=4) {
            progress = InitialAcquisition.advanceStored(request, signature, progress,
                progressSignature, enrollment.getPublic(), spans, LIMIT);
            progressSignature = sign(enrollment, progress);
            InitialAcquisition.verifyStored(request, signature, progress,
                progressSignature, enrollment.getPublic(), spans, LIMIT);
            check(json(progress).getJSONObject("checkpoint").getInt("step") == step);
            if (step==4) refused("unfinished journal", this::inspect);
        }
        Files.write(root.resolve("progress.json"), progress);
        byte[] original = progress;
        progress = progress.clone();
        progress[1] ^= 1;
        refused("changed signed bytes", this::inspect);
        progress = original;
        JSONObject lied = json(progress);
        lied.getJSONArray("movedParameters").remove(0);
        progress = utf8(lied);
        progressSignature = sign(enrollment, progress);
        refused("false signed tensor movement", this::inspect);
        progress = original;
        progressSignature = sign(enrollment, progress);
        byte[] raw = inspect();
        check(Arrays.equals(raw, inspect()));
        JSONObject row = json(raw);
        check(row.getString("schema").equals("asterion.initial-native-model-registry/1"));
        check(row.getString("requestSha256").equals(hash(request)));
        check(row.getString("checkpointSha256").equals(hash(progress)));
        check(row.getString("signerSha256").equals(hash(enrollment.getPublic().getEncoded())));
        check(row.getInt("parameterCount") == json(progress).getJSONArray("movedParameters").length());
        for (String falseField : new String[] {"packageCreated","accepted","qualityVerified","canonicalWrite"})
            check(!row.getBoolean(falseField));
        Files.write(root.resolve("registry.json"), raw);
        System.out.println(row.getString("profile")+" components="+row.getJSONArray("components").length()
            +" tensors="+row.getInt("parameterCount")+" registry="+raw.length+" sourceBound="
            +row.getBoolean("productionSourceBound"));
        ByteArrayOutputStream pack = new ByteArrayOutputStream();
        if (!row.getString("profile").equals("E07")) {
            check(!row.getBoolean("productionSourceBound"));
            refused("no independently acquired request resolver", () -> lower(pack,LIMIT));
            check(pack.size() == 0);
            return;
        }
        check(row.getBoolean("productionSourceBound"));
        refused("pack limit", () -> lower(new ByteArrayOutputStream(),1));
        refused("interrupted stream", () -> lower(new OutputStream() {
            @Override public void write(int b) throws IOException { throw new IOException("test interruption"); }
        }, LIMIT));
        byte[] plan = lower(pack,LIMIT);
        check(pack.size() > 0 && json(plan).getString("namespace").equals(namespace));
        Files.write(root.resolve("plan.json"), plan);
        Files.write(root.resolve("chunks.bin"), pack.toByteArray());
        ByteArrayOutputStream repeat = new ByteArrayOutputStream();
        check(Arrays.equals(plan,lower(repeat,LIMIT)));
        check(Arrays.equals(pack.toByteArray(),repeat.toByteArray()));
        JSONObject scope = lineage(row,plan);
        byte[] verified = verify(scope,plan);
        JSONObject stamp = json(verified);
        check(stamp.getString("planSha256").equals(hash(plan)));
        check(stamp.getString("lineageSha256").equals(hash(utf8(scope))));
        check(!stamp.getBoolean("packageCreated") && !stamp.getBoolean("qualityVerified"));
        Files.write(root.resolve("verification.json"),verified);
        JSONObject unordered = lineage(row,plan);
        unordered.getJSONArray("predecessors").remove(4);
        refused("missing predecessor", () -> verify(unordered,plan));
        JSONObject overlap = lineage(row,plan);
        overlap.getJSONArray("heldOutSha256").put(json(request).getJSONObject("authority")
            .getJSONArray("originals").getString(0));
        refused("construction evidence as held out", () -> verify(overlap,plan));
        byte[] changed = Arrays.copyOf(plan, plan.length + 1);
        changed[changed.length - 1] = ' ';
        refused("re-signed altered plan", () -> verify(lineage(row,changed),changed));
        System.out.println("Verified private lowering plan="+plan.length+" pack="+pack.size()
            +" chunks="+json(plan).getJSONArray("chunks").length());
    }
    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !args[0].equals("--synthetic"))
            throw new IllegalArgumentException("--synthetic <new test journal spans>");
        new InitialGenesisSmoke(new File(args[1])).run();
    }
}
