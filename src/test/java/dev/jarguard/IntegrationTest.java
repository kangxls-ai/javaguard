package dev.jarguard;

import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import javax.tools.ToolProvider;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;

/** End-to-end tests against freshly compiled fixture JARs, without test-framework dependencies. */
public final class IntegrationTest {
    private static int checks;
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("jarguard-test-");
        try {
            for (String release : List.of("8", "17")) exercise(root.resolve("java" + release), release);
            System.out.println("PASS " + checks + " checks (Java 8/17 class files on JVM " + Runtime.version() + ")");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }
    private static void exercise(Path root, String release) throws Exception {
        Files.createDirectories(root.resolve("src/demo"));
        Files.createDirectories(root.resolve("classes"));
        Path source = root.resolve("src/demo/Main.java");
        Files.writeString(source, """
                package demo;
                import java.io.*;
                import java.util.*;
                import java.util.function.Supplier;
                import java.lang.annotation.*;
                public class Main {
                    public interface Service { String value(); }
                    public static class Provider implements Service {
                        public String value() { return "service-value"; }
                    }
                    @Retention(RetentionPolicy.RUNTIME) public @interface Tag { String value(); }
                    @Tag("annotation-must-stay") public static class Annotated {
                        private String keepName() { return "annotated-value"; }
                    }
                    public static class Model implements Serializable {
                        private static final long serialVersionUID = 1L;
                        private String customer = "customer-value";
                        private Object readResolve() { return this; }
                    }
                    public static class Reflective {
                        private String calledByName() { return "reflective-value"; }
                    }
                    public static class Secret {
                        private String seed = "license-secret-7c12";
                        private String algorithm() { return seed; }
                        private String unicode() { return "中文\\u0000\\ud800"; }
                        public String run() {
                            Supplier<String> supplier = this::algorithm;
                            try {
                                if (supplier.get() != algorithm()) throw new AssertionError("intern");
                                return supplier.get() + unicode();
                            } catch (IllegalArgumentException e) { return "fallback"; }
                        }
                    }
                    public static void main(String[] args) throws Exception {
                        Secret s = new Secret();
                        if (!s.algorithm().equals("license-secret-7c12")) throw new AssertionError();
                        if (!s.run().equals("license-secret-7c12中文\\u0000\\ud800")) throw new AssertionError();
                        Model m = new Model();
                        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                        new ObjectOutputStream(bytes).writeObject(m);
                        Model copy = (Model) new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray())).readObject();
                        if (!copy.customer.equals("customer-value")) throw new AssertionError();
                        java.lang.reflect.Method method = Reflective.class.getDeclaredMethod("calledByName");
                        method.setAccessible(true);
                        if (!method.invoke(new Reflective()).equals("reflective-value")) throw new AssertionError();
                        if (!new Annotated().keepName().equals("annotated-value")) throw new AssertionError();
                        if (!Annotated.class.getAnnotation(Tag.class).value().equals("annotation-must-stay")) throw new AssertionError();
                        if (!ServiceLoader.load(Service.class).iterator().next().value().equals("service-value")) throw new AssertionError();
                        System.out.println("FIXTURE_OK");
                    }
                }
                """);
        int compiled = ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "--release", release, "-g", "-parameters", "-encoding", "UTF-8", "-d", root.resolve("classes").toString(), source.toString());
        check(compiled == 0, "fixture compilation");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        Manifest mf = new Manifest();
        mf.getMainAttributes().putValue("Manifest-Version", "1.0");
        mf.getMainAttributes().putValue("Main-Class", "demo.Main");
        ByteArrayOutputStream manifest = new ByteArrayOutputStream(); mf.write(manifest);
        entries.put("META-INF/MANIFEST.MF", manifest.toByteArray());
        try (var files = Files.walk(root.resolve("classes"))) {
            for (Path path : files.filter(Files::isRegularFile).sorted().toList()) {
                entries.put(root.resolve("classes").relativize(path).toString().replace('\\', '/'), Files.readAllBytes(path));
            }
        }
        entries.put("META-INF/services/demo.Main$Service", "demo.Main$Provider\n".getBytes(StandardCharsets.UTF_8));
        entries.put("application.properties", "mode=production\n".getBytes(StandardCharsets.UTF_8));
        Path input = root.resolve("input.jar"); jar(input, entries);
        byte[] original = Files.readAllBytes(input);
        check(exec(input).equals("FIXTURE_OK"), "unprotected fixture runs");
        Path config = root.resolve("guard.properties");
        String common = "input=input.jar\noutput=protected.jar\nmapping=map.txt\ninclude=demo.Main$*\n"
                + "exclude=demo.Main$Tag\nkeepMembers=demo.Main$Reflective#calledByName\n";
        Files.writeString(config, common + "renamePrivate=true\nencryptStrings=true\n");
        JarGuard.run(config);
        Path output = root.resolve("protected.jar");
        check(exec(output).equals("FIXTURE_OK"), "protected fixture runs with full JVM verification");
        check(Arrays.equals(original, Files.readAllBytes(input)), "input unchanged");
        try (JarFile result = new JarFile(output.toFile())) {
            byte[] secretBytes = result.getInputStream(result.getJarEntry("demo/Main$Secret.class")).readAllBytes();
            check(!new String(secretBytes, StandardCharsets.ISO_8859_1).contains("license-secret-7c12"), "target plaintext removed from constant pool");
            ClassNode c = new ClassNode(); new ClassReader(secretBytes).accept(c, 0);
            check(c.sourceFile == null, "source filename stripped");
            check(c.methods.stream().noneMatch(m -> m.name.equals("algorithm")), "private method renamed");
            check(c.fields.stream().noneMatch(f -> f.name.equals("seed")), "private field renamed");
            check(c.methods.stream().anyMatch(m -> m.name.equals("run")), "public method retained");
            check(c.methods.stream().allMatch(m -> m.localVariables == null || m.localVariables.isEmpty()), "locals removed");
            check(c.methods.stream().allMatch(m -> Arrays.stream(m.instructions.toArray()).noneMatch(i -> i instanceof LineNumberNode)), "lines removed");
            check(Arrays.equals(entries.get("application.properties"), result.getInputStream(result.getJarEntry("application.properties")).readAllBytes()), "resource bytes retained");
            ClassNode model = new ClassNode(); new ClassReader(result.getInputStream(result.getJarEntry("demo/Main$Model.class"))).accept(model, 0);
            check(model.fields.stream().anyMatch(f -> f.name.equals("customer")), "serialized field name retained");
            check(model.methods.stream().anyMatch(m -> m.name.equals("readResolve")), "serialization hook retained");
            var helpers = result.stream().filter(e -> e.getName().startsWith("dev/jarguard/runtime/")).toList();
            check(helpers.size() == 1, "single injected helper");
            byte[] helper = result.getInputStream(helpers.get(0)).readAllBytes();
            check((helper[7] & 255) == 52, "runtime template targets Java 8");
        }
        rejects(config, common, "existing output rejected");
        rejects(config, common + "overwrite=true\nrenamePrivate=maybe\n", "invalid boolean rejected");
        rejects(config, common + "overwrite=true\ntypo=true\n", "unknown setting rejected");
        rejects(config, "input=input.jar\noutput=input.jar\ninclude=**\n", "in-place overwrite rejected");
        rejects(config, "input=input.jar\noutput=other.jar\ninclude=missing.**\n", "empty selection rejected");
        // Default mode supports reflection without keep rules.
        Files.writeString(config, "\uFEFFinput=input.jar\noutput=safe.jar\nmapping=safe.txt\ninclude=demo.**\n");
        JarGuard.run(config);
        check(exec(root.resolve("safe.jar")).equals("FIXTURE_OK"), "default keeps reflective members");
        try (JarFile safe = new JarFile(root.resolve("safe.jar").toFile())) {
            check(safe.stream().noneMatch(e -> e.getName().startsWith("dev/jarguard/runtime/")), "default injects no runtime decoder");
        }
        Files.writeString(config, common.replace("output=protected.jar", "output=fast.jar")
                .replace("mapping=map.txt", "mapping=fast.txt") + "renamePrivate=true\n");
        JarGuard.run(config);
        check(exec(root.resolve("fast.jar")).equals("FIXTURE_OK"), "performance profile preserves behavior");
        try (JarFile fast = new JarFile(root.resolve("fast.jar").toFile())) {
            check(fast.stream().noneMatch(e -> e.getName().startsWith("dev/jarguard/runtime/")), "performance profile injects no runtime decoder");
            ClassNode c = new ClassNode();
            byte[] bytes = fast.getInputStream(fast.getJarEntry("demo/Main$Secret.class")).readAllBytes();
            new ClassReader(bytes).accept(c, 0);
            check(c.methods.stream().noneMatch(m -> m.name.equals("algorithm")), "performance profile still renames private methods");
            check(new String(bytes, StandardCharsets.ISO_8859_1).contains("license-secret-7c12"), "performance profile leaves literals without decryption overhead");
        }
        entries.put("META-INF/TEST.SF", "Signature-Version: 1.0\n".getBytes(StandardCharsets.UTF_8));
        jar(root.resolve("signed.jar"), entries);
        String signed = "input=signed.jar\noutput=unsigned.jar\nmapping=unsigned.txt\ninclude=demo.**\n";
        rejects(config, signed, "signed input refused by default");
        Files.writeString(config, signed + "stripSignatures=true\n"); JarGuard.run(config);
        try (JarFile result = new JarFile(root.resolve("unsigned.jar").toFile())) {
            check(result.getJarEntry("META-INF/TEST.SF") == null, "signature stripped only with opt-in");
        }
        check(exec(root.resolve("unsigned.jar")).equals("FIXTURE_OK"), "stripped fixture runs");
        entries.remove("META-INF/TEST.SF");
        entries.put("META-INF/versions/17/demo/Main.class", entries.get("demo/Main.class"));
        jar(root.resolve("mr.jar"), entries);
        rejects(config, "input=mr.jar\noutput=mr-out.jar\ninclude=demo.**\n", "multi-release refused");
        entries.remove("META-INF/versions/17/demo/Main.class");
        entries.put("BOOT-INF/lib/dependency.jar", new byte[0]);
        jar(root.resolve("fat.jar"), entries);
        rejects(config, "input=fat.jar\noutput=fat-out.jar\ninclude=demo.**\n", "nested JAR refused");
        check(!Files.exists(root.resolve("fat-out.jar")), "failure does not publish output");
    }
    private static void jar(Path target, Map<String, byte[]> entries) throws IOException {
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(target))) {
            for (var e : entries.entrySet()) {
                jar.putNextEntry(new JarEntry(e.getKey())); jar.write(e.getValue()); jar.closeEntry();
            }
        }
    }
    private static String exec(Path jar) throws Exception {
        String exe = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process process = new ProcessBuilder(exe, "-Xverify:all", "-jar", jar.toString()).redirectErrorStream(true).start();
        String text = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        if (process.waitFor() != 0) throw new AssertionError(text);
        return text;
    }
    private static void rejects(Path config, String text, String message) throws Exception {
        Files.writeString(config, text);
        try { JarGuard.run(config); } catch (Exception expected) { checks++; return; }
        throw new AssertionError(message);
    }
    private static void check(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
        checks++;
    }
}
