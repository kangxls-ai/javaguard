package dev.jarguard;

import org.objectweb.asm.*;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.*;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.*;
import java.util.jar.*;
import java.util.regex.Pattern;

/** Conservative, selective bytecode obfuscation for ordinary (thin) JARs. */
public final class JarGuard {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final long MAX_TOTAL = 256L * 1024 * 1024;
    private static final int MAX_ENTRY = 32 * 1024 * 1024;
    private static final Set<String> SERIAL_METHODS = Set.of(
            "readObject", "writeObject", "readObjectNoData", "readResolve", "writeReplace");

    public static void main(String[] args) {
        try {
            if (args.length != 2 || !args[0].equals("--config")) {
                throw new IllegalArgumentException("Usage: java -jar jar-guard.jar --config guard.properties");
            }
            run(Path.of(args[1]));
        } catch (Exception e) {
            System.err.println("JarGuard: " + e.getMessage());
            System.exit(1);
        }
    }

    public static void run(Path config) throws Exception {
        config = config.toAbsolutePath().normalize();
        Properties p = new Properties();
        try (BufferedReader reader = Files.newBufferedReader(config, StandardCharsets.UTF_8)) {
            reader.mark(1);
            if (reader.read() != 0xFEFF) reader.reset(); // Accept Windows UTF-8 BOM.
            p.load(reader);
        }
        Set<String> known = Set.of("input", "output", "include", "exclude", "keepMembers", "renamePrivate",
                "encryptStrings", "stripDebug", "stripSignatures", "overwrite", "mapping");
        for (String key : p.stringPropertyNames()) {
            if (!known.contains(key)) throw new IllegalArgumentException("Unknown property: " + key);
        }
        Path base = config.getParent();
        Path input = resolve(base, required(p, "input"));
        Path output = resolve(base, required(p, "output"));
        Path mapping = resolve(base, p.getProperty("mapping", output.getFileName() + ".mapping.txt"));
        if (same(input, output) || same(input, mapping) || same(output, mapping)) {
            throw new IllegalArgumentException("Input, output and mapping must be distinct files");
        }
        boolean overwrite = bool(p, "overwrite", false);
        for (Path target : List.of(output, mapping)) {
            if (Files.exists(target) && !overwrite) throw new IOException("Target exists: " + target);
        }
        List<Pattern> includes = patterns(required(p, "include"));
        if (includes.isEmpty()) throw new IllegalArgumentException("include must not be empty");
        List<Pattern> excludes = patterns(p.getProperty("exclude", ""));
        List<Pattern> keeps = patterns(p.getProperty("keepMembers", ""));
        boolean rename = bool(p, "renamePrivate", false);
        // String decryption adds work at each executed LDC; keep it explicitly opt-in.
        boolean encrypt = bool(p, "encryptStrings", false);
        boolean stripDebug = bool(p, "stripDebug", true);
        boolean stripSignatures = bool(p, "stripSignatures", false);
        LinkedHashMap<String, byte[]> entries = readJar(input);
        boolean signed = entries.keySet().stream().anyMatch(JarGuard::signature);
        Manifest manifest = null;
        for (var e : entries.entrySet()) {
            if (e.getKey().equalsIgnoreCase("META-INF/MANIFEST.MF")) {
                manifest = new Manifest(new ByteArrayInputStream(e.getValue()));
                signed |= hasDigest(manifest.getMainAttributes());
                signed |= manifest.getEntries().values().stream().anyMatch(JarGuard::hasDigest);
            }
        }
        if (signed && !stripSignatures) throw new IOException("Signed JAR: re-sign after obfuscation; opt in with stripSignatures=true");
        if (signed) {
            entries.keySet().removeIf(JarGuard::signature);
            if (manifest != null) {
                cleanDigest(manifest.getMainAttributes());
                manifest.getEntries().values().forEach(JarGuard::cleanDigest);
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                manifest.write(bytes);
                for (String name : new ArrayList<>(entries.keySet())) {
                    if (name.equalsIgnoreCase("META-INF/MANIFEST.MF")) entries.put(name, bytes.toByteArray());
                }
            }
        }
        Map<String, ClassNode> classes = new LinkedHashMap<>();
        Set<String> selected = new LinkedHashSet<>();
        for (var e : entries.entrySet()) {
            String path = e.getKey();
            if (path.endsWith(".jar") || path.startsWith("BOOT-INF/") || path.startsWith("WEB-INF/")) {
                throw new IOException("Only thin JARs are supported; extract/protect business JAR before packaging: " + path);
            }
            if (!path.endsWith(".class")) continue;
            if (path.startsWith("META-INF/versions/") || path.equals("module-info.class")) {
                throw new IOException("Multi-release and modular JARs are not supported: " + path);
            }
            ClassNode c = new ClassNode();
            new ClassReader(e.getValue()).accept(c, 0);
            if (!path.equals(c.name + ".class")) throw new IOException("Class path/name mismatch: " + path);
            classes.put(c.name, c);
            if (matches(includes, c.name) && !matches(excludes, c.name)) selected.add(c.name);
        }
        if (selected.isEmpty()) throw new IOException("No classes matched include/exclude rules");
        String helper = "dev/jarguard/runtime/R" + HexFormat.of().formatHex(random(12));
        while (classes.containsKey(helper)) helper += "x";
        Map<String, String> methods = new LinkedHashMap<>();
        Map<String, String> fields = new LinkedHashMap<>();
        List<String> report = new ArrayList<>();
        report.add("JarGuard mapping v1 - confidential; never ship this file to customers");
        report.add("Input: " + input);
        report.add("Class names and public/protected/package members are preserved.");
        int id = 0;
        for (String name : selected) {
            ClassNode c = classes.get(name);
            report.add("SELECT " + name.replace('/', '.'));
            // Annotations and special JVM classes need framework-specific treatment.
            boolean eligible = rename && (c.access & (Opcodes.ACC_INTERFACE | Opcodes.ACC_ENUM | Opcodes.ACC_RECORD)) == 0
                    && !annotated(c.visibleAnnotations, c.invisibleAnnotations)
                    && c.methods.stream().noneMatch(m -> (m.access & Opcodes.ACC_NATIVE) != 0);
            if (!eligible) continue;
            Set<String> used = new HashSet<>();
            c.methods.forEach(m -> used.add(m.name));
            c.fields.forEach(f -> used.add(f.name));
            for (MethodNode m : c.methods) {
                if ((m.access & Opcodes.ACC_PRIVATE) == 0 || (m.access & (Opcodes.ACC_SYNTHETIC | Opcodes.ACC_NATIVE)) != 0
                        || m.name.startsWith("<") || SERIAL_METHODS.contains(m.name)
                        || annotated(m.visibleAnnotations, m.invisibleAnnotations)
                        || matches(keeps, name + "#" + m.name)) continue;
                String replacement;
                do { replacement = "m" + Integer.toString(id++, 36); } while (!used.add(replacement));
                methods.put(key(name, m.name, m.desc), replacement);
                report.add("METHOD " + name + "#" + m.name + m.desc + " -> " + replacement);
            }
            // Field names participate in serialization, ORM, JSON and reflection. Explicit keep rules required.
            for (FieldNode f : c.fields) {
                if ((f.access & Opcodes.ACC_PRIVATE) == 0 || (f.access & Opcodes.ACC_SYNTHETIC) != 0
                        || f.name.equals("serialVersionUID") || f.name.equals("serialPersistentFields")
                        || serializable(c, classes, new HashSet<>())
                        || annotated(f.visibleAnnotations, f.invisibleAnnotations)
                        || matches(keeps, name + "#" + f.name)) continue;
                String replacement;
                do { replacement = "f" + Integer.toString(id++, 36); } while (!used.add(replacement));
                fields.put(key(name, f.name, f.desc), replacement);
                report.add("FIELD " + name + "#" + f.name + ":" + f.desc + " -> " + replacement);
            }
        }
        Remapper remapper = new Remapper(Opcodes.ASM9) {
            @Override public String mapMethodName(String owner, String name, String desc) {
                return methods.getOrDefault(key(owner, name, desc), name);
            }
            @Override public String mapFieldName(String owner, String name, String desc) {
                return fields.getOrDefault(key(owner, name, desc), name);
            }
        };
        int strings = 0;
        for (ClassNode c : classes.values()) {
            if (selected.contains(c.name)) {
                if (stripDebug) {
                    c.sourceFile = null;
                    c.sourceDebug = null;
                }
                for (MethodNode m : c.methods) {
                    if (stripDebug) {
                        m.localVariables = null;
                        m.parameters = null;
                        m.visibleLocalVariableAnnotations = null;
                        m.invisibleLocalVariableAnnotations = null;
                    }
                    for (AbstractInsnNode insn : m.instructions.toArray()) {
                        if (stripDebug && insn instanceof LineNumberNode) m.instructions.remove(insn);
                        if (encrypt && insn instanceof LdcInsnNode ldc && ldc.cst instanceof String text && !text.isEmpty()) {
                            // Base64 payload must fit the CONSTANT_Utf8 length limit.
                            if (text.length() > 24000) { report.add("SKIP_LONG_STRING " + c.name + "#" + m.name); continue; }
                            ldc.cst = encode(text);
                            m.instructions.insert(ldc, new MethodInsnNode(Opcodes.INVOKESTATIC, helper,
                                    "decode", "(Ljava/lang/String;)Ljava/lang/String;", false));
                            strings++;
                        }
                    }
                }
            }
            // Rewrite references in ALL input classes, including callers outside selected packages.
            ClassWriter writer = new ClassWriter(0);
            c.accept(new ClassRemapper(writer, remapper));
            entries.put(c.name + ".class", writer.toByteArray());
        }
        if (strings > 0) {
            byte[] runtime;
            try (InputStream in = JarGuard.class.getResourceAsStream("/dev/jarguard/StringRuntime.class")) {
                if (in == null) throw new IOException("Missing runtime template");
                runtime = in.readAllBytes();
            }
            ClassWriter writer = new ClassWriter(0);
            final String helperName = helper;
            new ClassReader(runtime).accept(new ClassRemapper(writer, new Remapper(Opcodes.ASM9) {
                @Override public String map(String name) {
                    return name.equals("dev/jarguard/StringRuntime") ? helperName : name;
                }
            }), ClassReader.SKIP_DEBUG);
            entries.put(helper + ".class", writer.toByteArray());
            report.add("RUNTIME " + helper);
        }
        report.add("COUNTS classes=" + selected.size() + " methods=" + methods.size()
                + " fields=" + fields.size() + " strings=" + strings);
        Files.createDirectories(output.getParent());
        Files.createDirectories(mapping.getParent());
        Path temp = Files.createTempFile(output.getParent(), ".jarguard-", ".jar");
        try {
            try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(temp))) {
                for (var e : entries.entrySet()) {
                    JarEntry entry = new JarEntry(e.getKey());
                    entry.setTime(0);
                    jar.putNextEntry(entry);
                    jar.write(e.getValue());
                    jar.closeEntry();
                }
            }
            // Publish only fully written artifacts; never modify the input.
            if (overwrite) Files.write(mapping, report, StandardCharsets.UTF_8);
            else Files.write(mapping, report, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            if (overwrite) Files.move(temp, output, StandardCopyOption.REPLACE_EXISTING);
            else Files.move(temp, output);
        } finally { Files.deleteIfExists(temp); }
        System.out.println(report.get(report.size() - 1));
        System.out.println("Output: " + output);
        System.out.println("Mapping: " + mapping);
    }

    private static boolean serializable(ClassNode c, Map<String, ClassNode> classes, Set<String> seen) {
        if (!seen.add(c.name)) return false;
        for (String iface : c.interfaces) {
            if (iface.equals("java/io/Serializable") || iface.equals("java/io/Externalizable")) return true;
            ClassNode parent = classes.get(iface);
            // Unknown external interfaces may extend Serializable; retain fields conservatively.
            if (parent == null || serializable(parent, classes, seen)) return true;
        }
        if (c.superName == null || c.superName.equals("java/lang/Object")) return false;
        ClassNode parent = classes.get(c.superName);
        return parent == null || serializable(parent, classes, seen);
    }

    private static LinkedHashMap<String, byte[]> readJar(Path path) throws IOException {
        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        long total = 0;
        try (JarInputStream jar = new JarInputStream(Files.newInputStream(path), false)) {
            // JarInputStream consumes the manifest. Restore it explicitly.
            Manifest mf = jar.getManifest();
            if (mf != null) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                mf.write(bytes);
                entries.put("META-INF/MANIFEST.MF", bytes.toByteArray());
            }
            JarEntry entry;
            while ((entry = jar.getNextJarEntry()) != null) {
                String name = entry.getName();
                if (name.startsWith("/") || name.contains("\\") || Arrays.asList(name.split("/")).contains("..")) {
                    throw new IOException("Invalid JAR entry: " + name);
                }
                byte[] data = jar.readNBytes(MAX_ENTRY + 1);
                if (data.length > MAX_ENTRY || (total += data.length) > MAX_TOTAL) throw new IOException("JAR exceeds size limits");
                if (entries.putIfAbsent(name, data) != null) throw new IOException("Duplicate JAR entry: " + name);
                if (entries.size() > 50000) throw new IOException("Too many JAR entries");
            }
        }
        // Renaming/rewriting invalidates the optional JAR index.
        entries.remove("META-INF/INDEX.LIST");
        return entries;
    }

    private static String encode(String value) throws Exception {
        byte[] key = random(16), iv = random(12), plain = new byte[value.length() * 2];
        for (int i = 0; i < value.length(); i++) {
            plain[2 * i] = (byte) (value.charAt(i) >>> 8);
            plain[2 * i + 1] = (byte) value.charAt(i);
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(key); out.write(iv); out.write(cipher.doFinal(plain));
        return Base64.getEncoder().encodeToString(out.toByteArray());
    }
    private static byte[] random(int count) { byte[] b = new byte[count]; RANDOM.nextBytes(b); return b; }
    private static String key(String owner, String name, String desc) { return owner + "#" + name + desc; }
    private static boolean annotated(List<?> a, List<?> b) { return a != null && !a.isEmpty() || b != null && !b.isEmpty(); }
    private static Path resolve(Path base, String s) { return base.resolve(s).toAbsolutePath().normalize(); }
    private static boolean same(Path a, Path b) throws IOException {
        return a.equals(b) || Files.exists(a) && Files.exists(b) && Files.isSameFile(a, b);
    }
    private static String required(Properties p, String key) {
        String value = p.getProperty(key, "").trim();
        if (value.isEmpty()) throw new IllegalArgumentException("Missing property: " + key);
        return value;
    }
    private static boolean bool(Properties p, String key, boolean fallback) {
        String s = p.getProperty(key, Boolean.toString(fallback)).trim();
        if (!s.equals("true") && !s.equals("false")) throw new IllegalArgumentException("Expected true/false: " + key);
        return Boolean.parseBoolean(s);
    }
    private static List<Pattern> patterns(String input) {
        List<Pattern> result = new ArrayList<>();
        for (String item : input.split(",")) {
            String s = item.trim().replace('.', '/');
            if (s.isEmpty()) continue;
            StringBuilder regex = new StringBuilder("^");
            for (int i = 0; i < s.length(); i++) {
                if (s.charAt(i) == '*') {
                    if (i + 1 < s.length() && s.charAt(i + 1) == '*') { regex.append(".*"); i++; }
                    else regex.append("[^/]*");
                } else regex.append(Pattern.quote(String.valueOf(s.charAt(i))));
            }
            result.add(Pattern.compile(regex.append('$').toString()));
        }
        return result;
    }
    private static boolean matches(List<Pattern> patterns, String s) { return patterns.stream().anyMatch(p -> p.matcher(s).matches()); }
    private static boolean signature(String name) {
        String s = name.toUpperCase(Locale.ROOT);
        if (!s.startsWith("META-INF/") || s.substring(9).contains("/")) return false;
        return s.endsWith(".SF") || s.endsWith(".RSA") || s.endsWith(".DSA") || s.endsWith(".EC") || s.startsWith("META-INF/SIG-");
    }
    private static boolean hasDigest(Attributes a) {
        return a.keySet().stream().anyMatch(k -> digest(k.toString()));
    }
    private static boolean digest(String key) {
        String k = key.toUpperCase(Locale.ROOT);
        return k.contains("-DIGEST") || k.equals("SIGNATURE-VERSION") || k.equals("MAGIC");
    }
    private static void cleanDigest(Attributes a) { a.keySet().removeIf(k -> digest(k.toString())); }
}
