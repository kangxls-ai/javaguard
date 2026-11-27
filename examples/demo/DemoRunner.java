import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;

/** Run from repository root: java examples/demo/DemoRunner.java --tool target/jar-guard.jar */
public final class DemoRunner {
    private final Path repo = Path.of("").toAbsolutePath().normalize();
    private Path work;
    private int checks, commands;
    private final List<String> summary = new ArrayList<>();
    private record Result(int exit, String output) { }

    public static void main(String[] args) throws Exception {
        new DemoRunner().run(args);
    }

    private void run(String[] args) throws Exception {
        if (args.length != 2 || !args[0].equals("--tool")) {
            throw new IllegalArgumentException("Usage: java examples/demo/DemoRunner.java --tool <jar-guard.jar>");
        }
        Path tool = repo.resolve(args[1]).normalize();
        if (!Files.isRegularFile(tool) || !Files.isDirectory(repo.resolve("examples/demo/client/src"))) {
            throw new IllegalArgumentException("Run from repository root after building the tool; tool not found: " + tool);
        }
        Path build = Files.createDirectories(repo.resolve("build"));
        work = Files.createTempDirectory(build, "demo-");
        System.out.println("Demo artifacts: " + work);
        Path client = Files.createDirectories(work.resolve("client-classes"));
        Path issuer = Files.createDirectories(work.resolve("issuer-classes"));
        Path tests = Files.createDirectories(work.resolve("test-classes"));
        Path keys = Files.createDirectories(work.resolve("issuer-data"));
        Path licenses = Files.createDirectories(work.resolve("licenses"));
        Path privateKey = keys.resolve("private.der"), publicKey = keys.resolve("public.der");

        stage("1/6 Compile separate client and issuer");
        List<String> clientSources = sourceFiles(repo.resolve("examples/demo/client/src"));
        clientSources.add(repo.resolve("examples/license/LicenseVerifier.java").toString());
        compile(client, null, clientSources);
        List<String> issuerSources = sourceFiles(repo.resolve("examples/demo/issuer/src"));
        issuerSources.add(repo.resolve("examples/license/LicenseIssuer.java").toString());
        compile(issuer, null, issuerSources);
        compile(tests, client + File.pathSeparator + issuer,
                List.of(repo.resolve("examples/license/LicenseSelfTest.java").toString()));
        String testCp = tests + File.pathSeparator + client + File.pathSeparator + issuer;
        Result self = execute(List.of(java(), "-Xverify:all", "-cp", testCp,
                "dev.jarguard.examples.license.LicenseSelfTest"));
        require(self.exit == 0 && self.output.contains("PASS 13 license checks"), "13 license unit checks");

        stage("2/6 Generate temporary demo keys and signed licenses");
        issuer(issuer, "keygen", privateKey.toString(), publicKey.toString());
        Path trusted = client.resolve("license/trusted-public.der");
        Files.createDirectories(trusted.getParent());
        Files.copy(publicKey, trusted);
        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        issue(issuer, privateKey, licenses.resolve("valid.license"), "javaguard-demo", now.minusSeconds(60), now.plusSeconds(86400), "pricing,export");
        issue(issuer, privateKey, licenses.resolve("expired.license"), "javaguard-demo", now.minusSeconds(7200), now.minusSeconds(3600), "pricing");
        issue(issuer, privateKey, licenses.resolve("wrong-product.license"), "another-product", now.minusSeconds(60), now.plusSeconds(86400), "pricing");
        issue(issuer, privateKey, licenses.resolve("no-feature.license"), "javaguard-demo", now.minusSeconds(60), now.plusSeconds(86400), "export");
        Path wrongPrivate = keys.resolve("other-private.der"), wrongPublic = keys.resolve("other-public.der");
        issuer(issuer, "keygen", wrongPrivate.toString(), wrongPublic.toString());
        issue(issuer, wrongPrivate, licenses.resolve("wrong-key.license"), "javaguard-demo", now.minusSeconds(60), now.plusSeconds(86400), "pricing");
        String valid = Files.readString(licenses.resolve("valid.license"));
        String[] parts = valid.split("\\.");
        byte[] payload = Base64.getUrlDecoder().decode(parts[0]);
        payload[8] ^= 1;
        Files.writeString(licenses.resolve("tampered.license"),
                Base64.getUrlEncoder().withoutPadding().encodeToString(payload) + "." + parts[1]);
        Files.writeString(licenses.resolve("malformed.license"), "not.a.valid.license");
        Files.writeString(licenses.resolve("oversized.license"), "x".repeat(16385));

        Path original = work.resolve("business.jar"), protectedJar = work.resolve("business-protected.jar");
        success(List.of(executable("jar"), "--create", "--file", original.toString(),
                "--main-class", "demo.app.BusinessApp", "-C", client.toString(), "."));
        byte[] originalHash = hash(original);
        requireCleanClient(original);

        stage("3/6 Obfuscate only algorithm and license packages");
        Path config = work.resolve("guard.properties");
        Files.copy(repo.resolve("examples/demo/guard.properties"), config);
        Result transformed = execute(List.of(java(), "-jar", tool.toString(), "--config", config.toString()));
        require(transformed.exit == 0 && transformed.output.contains("COUNTS"), "CLI obfuscation succeeds");
        require(Arrays.equals(originalHash, hash(original)), "original JAR is unchanged");
        requireCleanClient(protectedJar);

        stage("4/6 Compare successful quotes and reject invalid licenses before/after");
        for (int quantity : List.of(1, 9, 10, 12, 10000)) {
            Result before = app(original, licenses.resolve("valid.license"), quantity);
            Result after = app(protectedJar, licenses.resolve("valid.license"), quantity);
            require(before.exit == 0 && after.exit == 0 && before.output.equals(after.output),
                    "same successful output for quantity=" + quantity);
            if (quantity == 12) {
                require(after.output.contains("TOTAL=CNY 1128.60"), "12 units cost CNY 1128.60");
                Files.writeString(work.resolve("successful-output.txt"), after.output);
            }
        }
        for (String name : List.of("expired", "wrong-product", "no-feature", "wrong-key", "tampered", "malformed", "oversized", "missing")) {
            for (Path jar : List.of(original, protectedJar)) {
                Result rejected = app(jar, licenses.resolve(name + ".license"), 12);
                require(rejected.exit == 2 && rejected.output.equals("LICENSE_REJECTED"),
                        name + " rejected by " + jar.getFileName());
            }
        }
        for (Path jar : List.of(original, protectedJar)) {
            require(app(jar, licenses.resolve("valid.license"), 0).exit == 3,
                    "business quantity validation retained in " + jar.getFileName());
        }

        stage("5/6 Inspect bytecode, mapping and retained reflection name");
        String before = inspect(original), after = inspect(protectedJar);
        Files.writeString(work.resolve("before-javap.txt"), before);
        Files.writeString(work.resolve("after-javap.txt"), after);
        require(before.contains("applyTierDiscount") && !after.contains("applyTierDiscount"), "private algorithm name changed");
        require(before.contains("LineNumberTable") && !after.contains("LineNumberTable"), "target line numbers removed");
        require(containsMarker(original) && !containsMarker(protectedJar), "target literal absent from protected constant pool");
        String mapping = Files.readString(work.resolve("business.mapping.txt"));
        require(mapping.contains("METHOD demo/core/PricingEngine#applyTierDiscount"), "mapping records algorithm rename");
        require(!mapping.contains("METHOD demo/core/QuoteFormatter#render"), "reflection entry name retained");

        stage("6/6 Demonstrate why reflection keep rules matter");
        String withoutKeep = Files.readString(config).replace("keepMembers=demo.core.QuoteFormatter#render", "keepMembers=")
                .replace("output=business-protected.jar", "output=business-without-keep.jar")
                .replace("mapping=business.mapping.txt", "mapping=without-keep.mapping.txt");
        Path brokenConfig = work.resolve("without-keep.properties");
        Files.writeString(brokenConfig, withoutKeep);
        success(List.of(java(), "-jar", tool.toString(), "--config", brokenConfig.toString()));
        Result reflectionFailure = app(work.resolve("business-without-keep.jar"), licenses.resolve("valid.license"), 12);
        require(reflectionFailure.exit == 3 && reflectionFailure.output.contains("NoSuchMethodException"),
                "removing keep rule produces the expected reflection failure");

        summary.add("PASS " + checks + " end-to-end assertions, plus 13 license checks");
        summary.add("Original SHA-256: " + HexFormat.of().formatHex(hash(original)));
        summary.add("Protected SHA-256: " + HexFormat.of().formatHex(hash(protectedJar)));
        summary.add("Generated keys are DEMO ONLY. Ship neither issuer-data nor mappings/logs.");
        Files.write(work.resolve("summary.txt"), summary, StandardCharsets.UTF_8);
        Files.writeString(build.resolve("latest-demo.txt"), work.toString());
        System.out.println(summary.get(summary.size() - 4));
        System.out.println("See summary.txt, successful-output.txt, before-javap.txt and after-javap.txt in " + work);
    }

    private void compile(Path out, String cp, List<String> sources) throws Exception {
        List<String> cmd = new ArrayList<>(List.of(executable("javac"), "--release", "17", "-g", "-parameters",
                "-encoding", "UTF-8", "-d", out.toString()));
        if (cp != null) cmd.addAll(List.of("-cp", cp));
        cmd.addAll(sources); success(cmd);
    }
    private static List<String> sourceFiles(Path dir) throws IOException {
        try (var paths = Files.walk(dir)) {
            return new ArrayList<>(paths.filter(p -> p.toString().endsWith(".java")).sorted().map(Path::toString).toList());
        }
    }
    private void issuer(Path classes, String... args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of(java(), "-cp", classes.toString(), "demo.issuer.LicenseCli"));
        cmd.addAll(Arrays.asList(args)); success(cmd);
    }
    private void issue(Path classes, Path key, Path license, String product, Instant issued, Instant expires, String features) throws Exception {
        issuer(classes, "issue", key.toString(), license.toString(), "demo-customer-001", product,
                issued.toString(), expires.toString(), features);
    }
    private Result app(Path jar, Path license, int quantity) throws Exception {
        return execute(List.of(java(), "-Xverify:all", "-jar", jar.toString(), license.toString(), Integer.toString(quantity)));
    }
    private String inspect(Path jar) throws Exception {
        Result result = execute(List.of(executable("javap"), "-p", "-c", "-l", "-classpath", jar.toString(), "demo.core.PricingEngine"));
        if (result.exit != 0) throw new AssertionError(result.output);
        return result.output;
    }
    private boolean containsMarker(Path jar) throws IOException {
        try (JarFile file = new JarFile(jar.toFile())) {
            byte[] bytes = file.getInputStream(file.getJarEntry("demo/core/PricingEngine.class")).readAllBytes();
            return new String(bytes, StandardCharsets.ISO_8859_1).contains("PRICING_ENGINE_READY");
        }
    }
    private void requireCleanClient(Path jar) throws IOException {
        try (JarFile file = new JarFile(jar.toFile())) {
            List<String> names = file.stream().map(e -> e.getName()).toList();
            require(names.stream().noneMatch(n -> n.contains("LicenseIssuer") || n.contains("LicenseCli")
                    || n.contains("SelfTest") || n.endsWith(".license") || n.contains("private.der")),
                    "client contains no issuer, tests, license token or private key: " + jar.getFileName());
            require(file.getJarEntry("license/trusted-public.der") != null, "client embeds a trusted public key");
        }
    }
    private void success(List<String> cmd) throws Exception {
        Result result = execute(cmd);
        if (result.exit != 0) throw new AssertionError("Command failed: " + cmd + "\n" + result.output);
    }
    private Result execute(List<String> cmd) throws Exception {
        Path log = work.resolve(String.format(Locale.ROOT, "command-%02d.log", ++commands));
        Process process = new ProcessBuilder(cmd).directory(repo.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!process.waitFor(90, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IOException("Command timed out: " + cmd);
        }
        return new Result(process.exitValue(), Files.readString(log, StandardCharsets.UTF_8).trim());
    }
    private static byte[] hash(Path path) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path));
    }
    private static String java() { return executable("java"); }
    private static String executable(String command) {
        return Path.of(System.getProperty("java.home"), "bin",
                command + (System.getProperty("os.name").startsWith("Windows") ? ".exe" : "")).toString();
    }
    private void stage(String message) { System.out.println(message); }
    private void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++; summary.add("PASS " + message);
    }
}
