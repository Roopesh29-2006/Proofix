package com.proofix.agent.relate;

import java.util.List;
import java.util.regex.Pattern;

/**
 * The last check before a string goes into the export: no file paths, addresses, host names,
 * secrets or SQL text. A refusal names the node and property and why, never the value itself.
 * The exporter only copies whitelisted properties, so a refusal means DevBuddy's data held
 * something it should not; the export stops instead of guessing what to cut.
 */
public final class ExportGuard {
    private ExportGuard() {}

    /** The export was refused; the message holds the place and the reason, and the value only masked. */
    public static final class Refused extends Exception {
        public Refused(String message) {
            super(message);
        }
    }

    private record Rule(String why, Pattern pattern, boolean urlPathsToo) {}

    private static final String TLDS = "com|net|org|io|dev|app|cloud|internal|local|lan|corp|home|co|ai|info|biz|edu|gov";

    private static final List<Rule> RULES = List.of(
            new Rule("looks like a Windows drive path", Pattern.compile("(?i)(?<![A-Za-z])[a-z]:[\\\\/]"), true),
            new Rule("looks like a network share path", Pattern.compile("\\\\\\\\"), true),
            new Rule("looks like a home or system folder path",
                    Pattern.compile("(^|[\\s'\"=])(/home/|/Users/|/root/|/tmp/|/var/|/etc/|~/)"), false),
            new Rule("holds an address with a scheme (://)", Pattern.compile("://"), true),
            new Rule("holds an @ (user name or address)", Pattern.compile("@"), true),
            new Rule("looks like an IP address", Pattern.compile("(?<![\\d.])\\d{1,3}(\\.\\d{1,3}){3}(?![\\d.])"), true),
            new Rule("names localhost", Pattern.compile("(?i)(?<![A-Za-z0-9])localhost(?![A-Za-z0-9])"), true),
            new Rule("looks like a host name", Pattern.compile(
                    "(?<![\\w.-])[a-z0-9-]+(\\.[a-z0-9-]+)*\\.(" + TLDS + ")(?![\\w.-])"), true),
            new Rule("looks like a secret", Pattern.compile(
                    "(?i)(password|passwd|pwd|secret|token|api[_-]?key|private[_-]?key)\\s*[=:]"
                            + "|(?i)\\bbearer\\s+[A-Za-z0-9._~+/-]{8,}"
                            + "|\\bAKIA[0-9A-Z]{16}\\b|\\bgh[pousr]_[A-Za-z0-9]{20,}|\\bsk-[A-Za-z0-9_-]{16,}"
                            + "|-----BEGIN [A-Z ]*PRIVATE KEY-----"), true),
            new Rule("looks like SQL text", Pattern.compile(
                    "(?is)\\bselect\\b.+\\bfrom\\b|\\binsert\\s+into\\b|\\bupdate\\s+\\S+\\s+set\\b|\\bdelete\\s+from\\b"
                            + "|\\bcreate\\s+table\\b|\\bdrop\\s+table\\b"), true));

    /**
     * Checks one string. {@code urlPath} is true for an endpoint's URL path, where a leading
     * {@code /home/} is a route, not a folder.
     */
    public static void check(String where, String value, boolean urlPath) throws Refused {
        for (Rule r : RULES) {
            if (urlPath && !r.urlPathsToo()) continue;
            if (r.pattern().matcher(value).find()) {
                throw new Refused("refused to export: " + where + " " + r.why() + " (" + masked(value) + ")");
            }
        }
    }

    static String masked(String value) {
        return "value hidden, " + value.length() + (value.length() == 1 ? " character" : " characters");
    }
}
