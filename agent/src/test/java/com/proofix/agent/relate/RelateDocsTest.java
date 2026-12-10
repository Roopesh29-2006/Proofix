package com.proofix.agent.relate;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The Relate docs and examples agree: each question file is the query QUESTIONS.md shows, and the files the READMEs name exist. */
class RelateDocsTest {

    static final Path REPO = Path.of("..").toAbsolutePath().normalize();

    static String read(String rel) throws Exception {
        return Files.readString(REPO.resolve(rel)).replace("\r\n", "\n");
    }

    @Test
    void everyQuestionFileIsTheQueryInQuestionsMd() throws Exception {
        String doc = read("docs/relate/QUESTIONS.md");
        List<Path> files;
        try (var l = Files.list(REPO.resolve("examples/relate/questions"))) {
            files = l.filter(p -> p.toString().endsWith(".cypher")).sorted().toList();
        }
        assertEquals(5, files.size());
        for (Path f : files) {
            String q = Files.readString(f).replace("\r\n", "\n").strip();
            assertTrue(doc.contains("```cypher\n" + q + "\n```"), f.getFileName() + " is shown in QUESTIONS.md");
        }
    }

    @Test
    void theReadmesNameFilesThatExist() throws Exception {
        String all = read("README.md") + read("docs/relate/README.md");
        for (String f : List.of("examples/relate/quickcart.rl", "examples/relate/questions/1-why-is-it-slow.cypher",
                "examples/relate/questions/5-did-the-fix-work.cypher", "docs/relate/QUESTIONS.md", "docs/relate/README.md")) {
            assertTrue(Files.isRegularFile(REPO.resolve(f)), f);
            assertTrue(all.contains(f) || all.contains(f.replace('/', '\\')), "a README names " + f);
        }
        assertTrue(read("README.md").contains("Relate by Neo4j"));
        assertTrue(all.contains("--read-only"), "agent access is read-only");
    }
}
