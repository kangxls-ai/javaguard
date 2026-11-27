package demo.issuer;

import dev.jarguard.examples.license.LicenseIssuer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.*;

/** Local demonstration issuer. Production private keys belong in a controlled signing service. */
public final class LicenseCli {
    public static void main(String[] args) throws Exception {
        if (args.length == 3 && args[0].equals("keygen")) {
            KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            // CREATE_NEW prevents accidental replacement of a previously generated key.
            Files.write(Path.of(args[1]), pair.getPrivate().getEncoded(), StandardOpenOption.CREATE_NEW);
            Files.write(Path.of(args[2]), pair.getPublic().getEncoded(), StandardOpenOption.CREATE_NEW);
            System.out.println("DEMO_KEYS_CREATED");
        } else if (args.length == 8 && args[0].equals("issue")) {
            PrivateKey key = KeyFactory.getInstance("Ed25519").generatePrivate(
                    new PKCS8EncodedKeySpec(Files.readAllBytes(Path.of(args[1]))));
            String token = LicenseIssuer.issue(key, args[3], args[4], Instant.parse(args[5]),
                    Instant.parse(args[6]), Set.copyOf(Arrays.asList(args[7].split(","))));
            Files.writeString(Path.of(args[2]), token, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            System.out.println("DEMO_LICENSE_ISSUED");
        } else {
            throw new IllegalArgumentException("Usage:\n"
                    + "keygen <private.der> <public.der>\n"
                    + "issue <private.der> <out.license> <id> <product> <issued-ISO> <expires-ISO> <feature1,feature2>");
        }
    }
}
