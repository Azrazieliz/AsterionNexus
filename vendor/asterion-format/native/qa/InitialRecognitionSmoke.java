// Host-only. One disposable E08 image with ephemeral engineering key.
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import org.asterion.runtime.InitialAcquisition;
import org.json.JSONObject;

public final class InitialRecognitionSmoke {
    private static final long LIMIT = 512L << 20;
    private static byte[] sign(KeyPair key, byte[] raw) throws Exception {
        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(key.getPrivate());
        signer.update(raw);
        return signer.sign();
    }
    private static JSONObject json(byte[] raw) {
        return new JSONObject(new String(raw, StandardCharsets.UTF_8));
    }
    private static void run(File spans, KeyPair key) throws Exception {
        byte[] request = Files.readAllBytes(spans.getParentFile().toPath().resolve("request.json"));
        if (!"E08".equals(json(request).getString("profile"))) throw new AssertionError();
        byte[] signature = sign(key, request), raw = null, proof = null;
        for (int step=4; step<=16; step+=4) {
            raw = InitialAcquisition.advanceStored(request, signature, raw, proof, key.getPublic(), spans, LIMIT);
            proof = sign(key,raw);
            JSONObject checkpoint = json(raw).getJSONObject("checkpoint");
            if (checkpoint.getInt("step") != step) throw new AssertionError();
            InitialAcquisition.verifyStored(request, signature, raw, proof, key.getPublic(), spans, LIMIT);
            System.out.printf("Reopened E08 step %d, %d slots%n", step, checkpoint.getJSONObject("parameters").length());
        }
        byte[] receipt = InitialAcquisition.inspectFirstStored(request, signature, raw, proof, key.getPublic(), spans, LIMIT);
        if (!Arrays.equals(receipt, InitialAcquisition.inspectFirstStored(
                request, signature, raw, proof, key.getPublic(), spans, LIMIT))) throw new AssertionError();
        JSONObject record = json(receipt);
        if (!"E08".equals(record.getString("profile")) || record.getBoolean("accepted") ||
                record.getBoolean("qualityVerified") || record.getBoolean("packageCreated")) throw new AssertionError();
        System.out.println("Reproducible private E08 inspection; not a package or acceptance.");
    }
    public static void main(String[] args) throws Exception {
        if ((args.length != 2 && args.length != 3) || !"--synthetic".equals(args[0])) throw new AssertionError();
        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
        gen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair key = gen.generateKeyPair();
        run(new File(args[1]).getCanonicalFile(), key);
        if (args.length == 3) {
            try {
                run(new File(args[2]).getCanonicalFile(), key);
                throw new AssertionError("Re-signed pixel substitution accepted");
            } catch (IOException expected) {
                if (!expected.getMessage().contains("recognition original pixels")) throw expected;
                System.out.println("Re-signed substitution refused.");
            }
        }
    }
}
