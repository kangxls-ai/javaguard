package demo.app;

import demo.core.PricingEngine;
import demo.core.QuoteFormatter;
import dev.jarguard.examples.license.LicenseVerifier;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;

/** Client entry point. The issuer and the private key are never packaged here. */
public final class BusinessApp {
    public static void main(String[] args) {
        if (args.length != 2) {
            System.err.println("Usage: java -jar business.jar <license-file> <quantity>");
            System.exit(1);
        }
        try {
            String token;
            try (InputStream in = Files.newInputStream(Path.of(args[0]))) {
                byte[] data = in.readNBytes(16385);
                if (data.length > 16384) throw new GeneralSecurityException("License rejected");
                token = new String(data, StandardCharsets.UTF_8).trim();
            }
            PublicKey trustedKey;
            try (InputStream in = BusinessApp.class.getResourceAsStream("/license/trusted-public.der")) {
                if (in == null) throw new GeneralSecurityException("Missing trusted public key");
                trustedKey = KeyFactory.getInstance("Ed25519")
                        .generatePublic(new X509EncodedKeySpec(in.readAllBytes()));
            }
            // Authenticate and authorize before entering the protected business operation.
            var rights = LicenseVerifier.verify(token, trustedKey, "javaguard-demo", "pricing", Clock.systemUTC());
            int quantity = Integer.parseInt(args[1]);
            PricingEngine engine = new PricingEngine();
            String price = new QuoteFormatter().format(engine.quote(quantity));
            System.out.println("LICENSE=" + rights.licenseId());
            System.out.println("TOTAL=" + price);
            System.out.println("ENGINE=" + engine.description());
        } catch (GeneralSecurityException | IOException e) {
            System.err.println("LICENSE_REJECTED");
            System.exit(2);
        } catch (IllegalArgumentException | ReflectiveOperationException e) {
            System.err.println("BUSINESS_ERROR: " + e.getClass().getSimpleName());
            System.exit(3);
        }
    }
}
