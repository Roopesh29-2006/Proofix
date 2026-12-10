package com.proofix.agent.polyglot;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The page's clone box takes only a plain https:// URL; git gets "--" before it. */
class GitCloneServiceTest {

    @TempDir
    Path dir;

    private static String refused(String value) {
        return assertThrows(IllegalArgumentException.class, () -> GitCloneService.requireHttpsUrl(value), value).getMessage();
    }

    @Test
    void httpIsRefused() {
        assertTrue(refused("http://example.invalid/org/repo.git").contains("Only https://"));
    }

    @Test
    void sshIsRefused() {
        assertTrue(refused("ssh://git@example.invalid/org/repo.git").contains("Only https://"));
    }

    @Test
    void gitProtocolIsRefused() {
        assertTrue(refused("git://example.invalid/org/repo.git").contains("Only https://"));
    }

    @Test
    void fileUrlIsRefused() {
        assertTrue(refused("file:///srv/repo.git").contains("Only https://"));
    }

    @Test
    void scpStyleUserAtHostIsRefused() {
        assertTrue(refused("git@example.invalid:org/repo.git").contains("Only https://"));
    }

    @Test
    void aLeadingDashIsRefused() {
        assertTrue(refused("-uX@example.invalid:x").contains("cannot start with"));
        assertTrue(refused("--upload-pack=x").contains("cannot start with"));
        assertTrue(refused("  -c core.x=y").contains("cannot start with"), "after stripping too");
    }

    @Test
    void aLocalFolderIsRefused() throws Exception {
        Path folder = Files.createDirectories(dir.resolve("my-app"));
        assertTrue(refused(folder.toString()).contains("Only https://"));
        assertTrue(refused("my-app").contains("Only https://"));
    }

    @Test
    void aUserNameOrTokenIsRefusedWithoutRepeatingIt() {
        for (String url : List.of("https://someone:s3cr3t-token@example.invalid/org/repo.git",
                "https://s3cr3t-token@example.invalid/org/repo.git",
                "https://someone:s3cr3t-token@example.invalid")) {
            String why = refused(url);
            assertEquals(GitCloneService.CREDENTIALS_IN_URL, why);
            assertTrue(why.contains("Git Credential Manager"), why);
            assertFalse(why.contains("s3cr3t") || why.contains("someone"), "the message never repeats the credentials");
        }
    }

    @Test
    void noRefusalMessageEverRepeatsTheValue() {
        for (String v : List.of("http://s3cr3t@example.invalid/x", "ssh://s3cr3t@example.invalid/x", "-s3cr3t",
                "https://s3cr3t:x@example.invalid/x", "https://exa mple.invalid/s3cr3t")) {
            assertFalse(refused(v).contains("s3cr3t"), v);
        }
    }

    @Test
    void blankSpacesAndHostlessAreRefused() {
        refused(null);
        refused("   ");
        refused("https://example.invalid/org/my repo.git");
        refused("https:///org/repo.git");
    }

    @Test
    void aPlainHttpsUrlIsAcceptedAndGitGetsTheRightArguments() {
        String url = GitCloneService.requireHttpsUrl("  https://example.invalid/org/repo.git ");
        assertEquals("https://example.invalid/org/repo.git", url);
        assertEquals("HTTPS://example.invalid/org/repo", GitCloneService.requireHttpsUrl("HTTPS://example.invalid/org/repo"),
                "the scheme is case-insensitive");

        Path target = dir.resolve("repo-1234");
        assertEquals(List.of("git", "clone", "--depth", "1", "--progress", "--", url, target.toString()),
                GitCloneService.cloneCommand(url, target, false));
        assertEquals(List.of("git", "-c", "http.sslBackend=openssl", "clone", "--depth", "1", "--progress", "--", url,
                target.toString()), GitCloneService.cloneCommand(url, target, true));
    }

    @Test
    void cloneHttpsRefusesBeforeRunningGitOrMakingAFolder() {
        GitCloneService svc = new GitCloneService(dir.resolve("clones"));
        assertThrows(IllegalArgumentException.class, () -> svc.cloneHttps("ssh://example.invalid/x.git", null));
        assertThrows(IllegalArgumentException.class, () -> svc.cloneHttps(dir.toString(), null));
        assertFalse(Files.exists(dir.resolve("clones")), "nothing was created for a refused value");
    }
}
