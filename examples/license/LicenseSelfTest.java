package dev.jarguard.examples.license;

import java.io.*;
import java.security.*;
import java.time.*;
import java.util.*;

public final class LicenseSelfTest {
    private static int checks;
    @FunctionalInterface interface Attempt { void run() throws Exception; }
    public static void main(String[] args) throws Exception {
        KeyPair keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        String token = LicenseIssuer.issue(keys.getPrivate(), "customer-001", "product-a", now,
                now.plusSeconds(3600), Set.of("algorithm-a", "export"));
        var rights = LicenseVerifier.verify(token, keys.getPublic(), "product-a", "algorithm-a", clock);
        if (!rights.licenseId().equals("customer-001")) throw new AssertionError();
        checks++;
        reject(() -> LicenseVerifier.verify(token, keys.getPublic(), "product-b", "algorithm-a", clock));
        reject(() -> LicenseVerifier.verify(token, keys.getPublic(), "product-a", "unlicensed", clock));
        reject(() -> LicenseVerifier.verify(token, keys.getPublic(), "product-a", "export",
                Clock.fixed(now.plusSeconds(3600), ZoneOffset.UTC)));
        reject(() -> LicenseVerifier.verify(token, keys.getPublic(), "product-a", "export",
                Clock.fixed(now.minusSeconds(301), ZoneOffset.UTC)));
        reject(() -> LicenseVerifier.verify(token, KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic(), "product-a", "export", clock));
        String[] parts = token.split("\\.");
        byte[] payload = Base64.getUrlDecoder().decode(parts[0]); payload[8] ^= 1;
        String tampered = Base64.getUrlEncoder().withoutPadding().encodeToString(payload) + "." + parts[1];
        reject(() -> LicenseVerifier.verify(tampered, keys.getPublic(), "product-a", "export", clock));
        byte[] signature = Base64.getUrlDecoder().decode(parts[1]); signature[0] ^= 1;
        String tamperedSignature = parts[0] + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(signature);
        reject(() -> LicenseVerifier.verify(tamperedSignature, keys.getPublic(), "product-a", "export", clock));
        reject(() -> LicenseVerifier.verify("bad.token.extra", keys.getPublic(), "product-a", "export", clock));
        reject(() -> LicenseVerifier.verify("!.!", keys.getPublic(), "product-a", "export", clock));
        reject(() -> LicenseVerifier.verify(null, keys.getPublic(), "product-a", "export", clock));
        reject(() -> LicenseVerifier.verify("a".repeat(16385), keys.getPublic(), "product-a", "export", clock));
        // Correctly signed but malformed/trailing payload must also fail.
        byte[] trailing = Arrays.copyOf(Base64.getUrlDecoder().decode(parts[0]), Base64.getUrlDecoder().decode(parts[0]).length + 1);
        Signature signer = Signature.getInstance("Ed25519"); signer.initSign(keys.getPrivate()); signer.update(trailing);
        String extra = Base64.getUrlEncoder().withoutPadding().encodeToString(trailing) + "."
                + Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign());
        reject(() -> LicenseVerifier.verify(extra, keys.getPublic(), "product-a", "export", clock));
        System.out.println("PASS " + checks + " license checks");
    }
    private static void reject(Attempt attempt) throws Exception {
        try { attempt.run(); }
        catch (GeneralSecurityException | IOException expected) { checks++; return; }
        throw new AssertionError("Invalid license accepted");
    }
}
