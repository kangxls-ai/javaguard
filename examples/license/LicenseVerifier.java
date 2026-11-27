package dev.jarguard.examples.license;

import java.io.*;
import java.security.*;
import java.time.*;
import java.util.*;

/** Java 17+. Ship only this verifier, trusted public keys, and your business code. */
public final class LicenseVerifier {
    public record Entitlement(String licenseId, String product, Instant issuedAt,
                              Instant expiresAt, Set<String> features) { }

    public static Entitlement verify(String token, PublicKey trustedKey, String expectedProduct,
                                     String requiredFeature, Clock clock) throws GeneralSecurityException, IOException {
        if (token == null || token.length() > 16384) throw invalid();
        String[] parts = token.split("\\.", -1);
        if (parts.length != 2) throw invalid();
        byte[] payload, signature;
        try {
            payload = Base64.getUrlDecoder().decode(parts[0]);
            signature = Base64.getUrlDecoder().decode(parts[1]);
        } catch (IllegalArgumentException e) { throw invalid(); }
        if (payload.length > 8192 || signature.length != 64) throw invalid();
        Signature verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(trustedKey);
        verifier.update(payload);
        if (!verifier.verify(signature)) throw invalid();

        // Only parse claims AFTER authentication. Never accept an algorithm or a key from the token.
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
            if (in.readInt() != 0x4A474C31) throw invalid(); // JGL1, one fixed format/algorithm
            String id = in.readUTF(), product = in.readUTF();
            Instant issued = Instant.ofEpochSecond(in.readLong());
            Instant expires = Instant.ofEpochSecond(in.readLong());
            int count = in.readUnsignedShort();
            if (count > 128) throw invalid();
            Set<String> features = new HashSet<>();
            for (int i = 0; i < count; i++) {
                String feature = in.readUTF();
                if (feature.isBlank() || !features.add(feature)) throw invalid();
            }
            Instant now = clock.instant();
            if (in.available() != 0 || id.isBlank() || !product.equals(expectedProduct)
                    || !expires.isAfter(issued) || issued.isAfter(now.plusSeconds(300))
                    || !now.isBefore(expires) || !features.contains(requiredFeature)) throw invalid();
            return new Entitlement(id, product, issued, expires, Set.copyOf(features));
        } catch (DateTimeException | IllegalArgumentException e) { throw invalid(); }
    }

    private static GeneralSecurityException invalid() {
        return new GeneralSecurityException("License rejected");
    }
}
