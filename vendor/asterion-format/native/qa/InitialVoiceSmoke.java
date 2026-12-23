// Ephemeral local enrollment only. No package authority or owner data.
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import org.asterion.runtime.InitialAcquisition;

public final class InitialVoiceSmoke {
    private static byte[] sign(KeyPair key, byte[] raw) throws Exception {
        Signature op = Signature.getInstance("SHA256withECDSA");
        op.initSign(key.getPrivate());
        op.update(raw);
        return op.sign();
    }
    private interface Attempt { void execute() throws IOException; }
    private static void refused(Attempt op, String reason) throws IOException {
        try {
            op.execute();
            throw new AssertionError("Unexpected success: " + reason);
        } catch (IOException expected) {
            if (expected.getMessage() == null || !expected.getMessage().contains(reason)) throw expected;
        }
    }

    public static void main(String[] args) throws Exception {
        File spans = new File(args[0]).getCanonicalFile();
        Path job = spans.getParentFile().toPath();
        byte[] request = Files.readAllBytes(job.resolve("request.json"));
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair key = generator.generateKeyPair();
        byte[] signature = sign(key, request);
        long maximum = 128L << 20;
        boolean study = args.length == 2 && "study".equals(args[1]);
        if (args.length == 2 && !study) {
            refused(() -> InitialAcquisition.advanceStored(request, signature, null, null,
                key.getPublic(), spans, maximum), args[1]);
            return;
        }
        byte[] prior = null, proof = null;
        for (int slice = 0; slice < 3; slice++) {
            byte[] result = InitialAcquisition.advanceStored(request, signature, prior, proof,
                key.getPublic(), spans, maximum);
            byte[] signed = sign(key, result);
            Path file = job.resolve("progress-" + slice + ".json");
            Files.write(file, result);
            prior = Files.readAllBytes(file);
            proof = signed;
            InitialAcquisition.verifyStored(request, signature, prior, proof, key.getPublic(), spans, maximum);
            if (slice < 2 || study)
                refused(() -> InitialAcquisition.inspectFirstStored(request, signature, result, signed,
                    key.getPublic(), spans, maximum), "E_INCOMPLETE");
        }
        if (study) return;
        byte[] registry = InitialAcquisition.inspectFirstStored(request, signature, prior, proof,
            key.getPublic(), spans, maximum);
        byte[] reopened = InitialAcquisition.inspectFirstStored(request, signature, prior, proof,
            key.getPublic(), spans, maximum);
        if (!Arrays.equals(registry, reopened)) throw new AssertionError("Voice registry changed on reopen");
        Files.write(job.resolve("registry.json"), registry);
        // Keep the authentic request, receipt and signer. A lost or corrupted
        // sample after fitting must break both readback and registry reopening.
        Path observed = spans.toPath().resolve("sample-" + args[2] + ".json");
        byte[] corrupted = Files.readAllBytes(observed);
        corrupted[corrupted.length / 2] ^= 1;
        Files.write(observed, corrupted);
        final byte[] finalReceipt = prior, finalProof = proof;
        refused(() -> InitialAcquisition.verifyStored(request, signature, finalReceipt, finalProof,
            key.getPublic(), spans, maximum), "E_INTEGRITY");
        refused(() -> InitialAcquisition.inspectFirstStored(request, signature, finalReceipt, finalProof,
            key.getPublic(), spans, maximum), "E_INTEGRITY");
    }
}
