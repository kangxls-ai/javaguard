package dev.jarguard;

import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Copied under a random name into the protected JAR. Compiled for Java 8. */
public final class StringRuntime {
    private StringRuntime() { }

    public static String decode(String payload) {
        try {
            byte[] packed = Base64.getDecoder().decode(payload);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(packed, 0, 16, "AES"),
                    new GCMParameterSpec(128, packed, 16, 12));
            byte[] plain = cipher.doFinal(packed, 28, packed.length - 28);
            // UTF-16 code units preserve even unpaired surrogates in class-file strings.
            char[] chars = new char[plain.length / 2];
            for (int i = 0; i < chars.length; i++) {
                chars[i] = (char) (((plain[2 * i] & 255) << 8) | (plain[2 * i + 1] & 255));
            }
            // LDC strings are interned; preserve observable reference equality.
            return new String(chars).intern();
        } catch (Exception e) {
            throw new IllegalStateException("String decoding failed", e);
        }
    }
}
