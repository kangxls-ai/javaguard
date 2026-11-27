package dev.jarguard.examples.license;

import java.io.*;
import java.security.*;
import java.time.*;
import java.util.*;

/** ISSUER SIDE ONLY. Do not package this class or a private key into customer software. */
public final class LicenseIssuer {
    public static String issue(PrivateKey privateKey, String id, String product, Instant issued,
                               Instant expires, Set<String> features) throws GeneralSecurityException, IOException {
        if (id == null || id.isBlank() || product == null || product.isBlank()
                || !expires.isAfter(issued) || features.isEmpty() || features.size() > 128
                || features.stream().anyMatch(f -> f == null || f.isBlank())) {
            throw new IllegalArgumentException("Invalid license claims");
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(0x4A474C31);
            out.writeUTF(id); out.writeUTF(product);
            out.writeLong(issued.getEpochSecond()); out.writeLong(expires.getEpochSecond());
            List<String> sorted = features.stream().sorted().toList();
            out.writeShort(sorted.size());
            for (String feature : sorted) out.writeUTF(feature);
        }
        byte[] payload = bytes.toByteArray();
        if (payload.length > 8192) throw new IllegalArgumentException("License too large");
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(privateKey); signer.update(payload);
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        return encoder.encodeToString(payload) + "." + encoder.encodeToString(signer.sign());
    }
}
