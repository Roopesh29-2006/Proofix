package com.proofix.agent.relate;

import com.proofix.runner.graph.GraphRules;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which table each Spring Data repository reads, from the code (not from traces: DevBuddy never
 * keeps SQL text). A repository interface extending a relational Spring Data base type
 * ({@link GraphRules#REPOSITORIES}) names its entity as the first type argument; the table is
 * the entity's {@code @Table(name)}, else its {@code @Entity(name)}, else its class name, turned
 * into lower case with underscores the way Spring Boot's default naming does. A name in quotes
 * or one that cannot be found is left out.
 */
public final class TableReader {
    private TableReader() {}

    static final int MAX_FILES = 20_000;
    static final long MAX_BYTES = 512 * 1024;
    private static final Set<String> SKIP_DIRS = Set.of(".git", "target", "build", "node_modules", ".gradle", ".idea", "out", "bin");

    private static final Pattern PACKAGE = Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)\\s*;");
    private static final Pattern IMPORT = Pattern.compile("(?m)^\\s*import\\s+([\\w.]+)\\s*;");
    private static final Pattern REPO = Pattern.compile("\\binterface\\s+(\\w+)(?:\\s*<[^{]*?>)?\\s+extends\\s+([^{]+)\\{");
    private static final Pattern BASE = Pattern.compile("(?:[\\w.]+\\.)?(\\w+)\\s*<\\s*([\\w.]+)\\s*[,>]");
    private static final Pattern ENTITY = Pattern.compile("@(?:[\\w.]+\\.)?Entity\\b(?:\\s*\\(([^)]*)\\))?");
    private static final Pattern TABLE = Pattern.compile("@(?:[\\w.]+\\.)?Table\\s*\\(([^)]*)\\)");
    private static final Pattern NAME_ARG = Pattern.compile("^\\s*(?:name\\s*=\\s*)?\"([^\"]*)\"|\\bname\\s*=\\s*\"([^\"]*)\"");
    private static final Pattern CLASS = Pattern.compile("\\bclass\\s+(\\w+)");
    private static final Pattern SAFE = Pattern.compile("[A-Za-z_][A-Za-z0-9_$]*");

    private record Source(String pkg, List<String> imports, String text) {}

    /** Repository fully qualified name -> table name, sorted. */
    public static Map<String, String> read(Path appDir) throws IOException {
        List<Source> sources = sources(appDir);
        Map<String, String> entities = new HashMap<>(); // entity FQN -> table
        for (Source s : sources) {
            Matcher e = ENTITY.matcher(s.text());
            if (!e.find()) continue;
            Matcher c = CLASS.matcher(s.text());
            if (!c.find(e.end())) continue;
            String cls = c.group(1);
            String name = cls;
            String entityName = arg(e.group(1));
            if (entityName != null) name = entityName;
            Matcher t = TABLE.matcher(s.text());
            if (t.find() && t.start() < c.start()) {
                String tn = arg(t.group(1));
                if (tn != null) name = tn;
            }
            if (!SAFE.matcher(name).matches()) continue;
            entities.put(fqn(s.pkg(), cls), snake(name));
        }
        Map<String, String> out = new TreeMap<>();
        for (Source s : sources) {
            Matcher r = REPO.matcher(s.text());
            while (r.find()) {
                Matcher b = BASE.matcher(r.group(2));
                while (b.find()) {
                    if (GraphRules.REPOSITORIES.get(b.group(1)) != GraphRules.RepoFamily.RELATIONAL) continue;
                    String table = entities.get(resolve(b.group(2), s, entities));
                    if (table != null) out.put(fqn(s.pkg(), r.group(1)), table);
                    break;
                }
            }
        }
        return out;
    }

    /** The entity's fully qualified name: written in full, imported, in the same package, or the only one with that name. */
    private static String resolve(String type, Source s, Map<String, String> entities) {
        if (type.contains(".")) return type;
        for (String i : s.imports()) if (i.endsWith("." + type)) return i;
        String same = fqn(s.pkg(), type);
        if (entities.containsKey(same)) return same;
        String only = null;
        for (String e : entities.keySet()) {
            if (e.equals(type) || e.endsWith("." + type)) {
                if (only != null) return null;
                only = e;
            }
        }
        return only;
    }

    private static String arg(String args) {
        if (args == null) return null;
        Matcher m = NAME_ARG.matcher(args);
        if (!m.find()) return null;
        String v = m.group(1) != null ? m.group(1) : m.group(2);
        return v == null || v.isBlank() ? null : v;
    }

    private static String fqn(String pkg, String cls) {
        return pkg.isEmpty() ? cls : pkg + "." + cls;
    }

    /** Spring Boot's default physical naming: an underscore between a lower-case letter and an upper-case one, then lower case. */
    static String snake(String name) {
        StringBuilder b = new StringBuilder(name.replace('.', '_'));
        for (int i = 1; i < b.length() - 1; i++) {
            if (Character.isLowerCase(b.charAt(i - 1)) && Character.isUpperCase(b.charAt(i)) && Character.isLowerCase(b.charAt(i + 1))) {
                b.insert(i++, '_');
            }
        }
        return b.toString().toLowerCase(Locale.ROOT);
    }

    private static List<Source> sources(Path root) throws IOException {
        List<Source> out = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                return !dir.equals(root) && SKIP_DIRS.contains(dir.getFileName().toString()) ? FileVisitResult.SKIP_SUBTREE
                        : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (out.size() >= MAX_FILES) return FileVisitResult.TERMINATE;
                if (!attrs.isRegularFile() || attrs.size() > MAX_BYTES || !file.getFileName().toString().endsWith(".java")) {
                    return FileVisitResult.CONTINUE;
                }
                String text;
                try {
                    text = stripComments(Files.readString(file, java.nio.charset.StandardCharsets.UTF_8));
                } catch (java.nio.charset.CharacterCodingException e) {
                    return FileVisitResult.CONTINUE;
                }
                Matcher p = PACKAGE.matcher(text);
                List<String> imports = new ArrayList<>();
                Matcher i = IMPORT.matcher(text);
                while (i.find()) imports.add(i.group(1));
                out.add(new Source(p.find() ? p.group(1) : "", imports, text));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                return FileVisitResult.CONTINUE;
            }
        });
        return out;
    }

    private static String stripComments(String s) {
        return s.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("(?m)//[^\\n\"]*$", " ");
    }
}
