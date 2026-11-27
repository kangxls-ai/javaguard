import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;

/** Source launcher, run from repository root after building tool and benchmark project. */
public final class Compare {
    public static void main(String[] args) throws Exception {
        if (args.length < 2 || args.length > 3 || !args[0].equals("--tool")
                || args.length == 3 && !args[2].equals("--quick")) {
            throw new IllegalArgumentException("Usage: java examples/performance/Compare.java --tool target/jar-guard.jar [--quick]");
        }
        boolean quick = args.length == 3;
        Path root = Path.of("").toAbsolutePath().normalize();
        Path tool = root.resolve(args[1]);
        Path source = root.resolve("examples/performance/target/benchmarks.jar");
        if (!Files.isRegularFile(tool) || !Files.isRegularFile(source)) {
            throw new IOException("Build root tool and examples/performance/pom.xml first");
        }
        Path work = Files.createTempDirectory(Files.createDirectories(root.resolve("build")), "performance-");
        Path original = work.resolve("original.jar");
        Files.copy(source, original);
        String java = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
        System.out.println("JMH results: " + work);
        System.out.println(quick ? "Exploratory quick run; do not treat as a production SLA." : "Full run; keep this machine idle.");
        for (String profile : List.of("fast", "encrypted")) {
            Path output = work.resolve(profile + ".jar");
            Path config = work.resolve(profile + ".properties");
            Files.writeString(config, "input=original.jar\noutput=" + profile + ".jar\nmapping=" + profile
                    + ".mapping.txt\ninclude=demo.perf.core.**\nrenamePrivate=true\nstripDebug=true\nencryptStrings="
                    + profile.equals("encrypted") + "\n");
            run(List.of(java, "-jar", tool.toString(), "--config", config.toString()), work.resolve(profile + "-obfuscation.log"));
            try (JarFile jar = new JarFile(output.toFile())) {
                boolean hasDecoder = jar.stream().anyMatch(e -> e.getName().startsWith("dev/jarguard/runtime/"));
                if (hasDecoder != profile.equals("encrypted")) throw new AssertionError("Unexpected runtime helper in " + profile);
            }
        }
        for (String profile : List.of("original", "fast", "encrypted")) {
            System.out.println("Measuring " + profile + " with JMH, two JVM forks...");
            List<String> command = new ArrayList<>(List.of(java, "-jar", work.resolve(profile + ".jar").toString(),
                    "demo.perf.Benchmarks.*", "-foe", "true", "-prof", "gc", "-rf", "json", "-rff", work.resolve(profile + ".json").toString()));
            if (quick) command.addAll(List.of("-wi", "2", "-i", "3", "-w", "500ms", "-r", "500ms"));
            Path log = work.resolve(profile + ".log");
            run(command, log);
            if (!Files.readString(log).contains("demo.perf.Benchmarks.numeric")
                    || !Files.readString(log).contains("demo.perf.Benchmarks.strings")) {
                throw new AssertionError("Missing benchmark results: " + log);
            }
        }
        Files.writeString(work.resolve("environment.txt"), "java.version=" + System.getProperty("java.version")
                + "\nos.name=" + System.getProperty("os.name") + "\nos.arch=" + System.getProperty("os.arch")
                + "\nquick=" + quick + "\nOrder: original, fast, encrypted; timing is environment-sensitive.\n");
        Files.writeString(root.resolve("build/latest-performance.txt"), work.toString());
        System.out.println("Completed. Compare *.json average ns/op, score confidence intervals, and gc.alloc.rate.norm B/op.");
        System.out.println("Result directory: " + work);
    }
    private static void run(List<String> command, Path log) throws Exception {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!process.waitFor(5, TimeUnit.MINUTES)) {
            process.destroyForcibly(); throw new IOException("Timed out; see " + log);
        }
        if (process.exitValue() != 0) throw new IOException("Command failed; see " + log + "\n" + Files.readString(log, StandardCharsets.UTF_8));
    }
}
