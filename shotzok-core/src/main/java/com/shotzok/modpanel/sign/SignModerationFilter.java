package com.shotzok.modpanel.sign;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure text filtering for player-edited signs. */
public final class SignModerationFilter {
    private static final Pattern DIRECT_LINK = Pattern.compile(
            "(?i)(?:https?://|www\\.)[^\\s]+|"
                    + "(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+"
                    + "[a-z]{2,24}"
                    + "(?::\\d{1,5})?(?:/[^\\s]*)?");
    /*
     * Obfuscated hosts. A literal dot with whitespace beside it is ordinary
     * punctuation far more often than an advert ("Keep out. Thanks",
     * "Mr. Bob"), and the spelled-out word "dot" appears in ordinary phrases
     * ("polka dot dress"), so each form needs progressively stronger evidence:
     *
     * - "[dot]" / "(dot)": unambiguous obfuscation, any alphabetic TLD.
     * - "name dot tld": the TLD must be in WORD_DOT_TLDS.
     * - "name . tld" / "name. tld": the TLD must be in SPACED_DOT_TLDS, which
     *   holds only TLDs that are not everyday English words, so a sentence
     *   break followed by "Be", "Me", "It" or "Enjoy" never matches.
     *
     * A dot with no whitespace ("evil.net") is DIRECT_LINK's job and keeps
     * accepting any alphabetic TLD.
     */
    static final String SPACED_DOT_TLDS =
            "com|net|org|gg|io|xyz|uk|de|nl|eu|ru|tk|cc|biz|info|tv";
    static final String WORD_DOT_TLDS = SPACED_DOT_TLDS
            + "|co|me|club|online|site|store|shop|host|fun|pro|dev|app|games|network";
    private static final String LABEL = "\\b[a-z0-9][a-z0-9-]{1,62}";
    private static final Pattern BRACKET_DOT_LINK = Pattern.compile(
            "(?i)" + LABEL + "\\s*(?:\\[\\s*dot\\s*]|\\(\\s*dot\\s*\\))\\s*"
                    + "[a-z]{2,24}\\b(?!\\.)");
    private static final Pattern WORD_DOT_LINK = Pattern.compile(
            "(?i)" + LABEL + "\\s+dot\\s+(?:" + WORD_DOT_TLDS + ")\\b(?!\\.)");
    private static final Pattern SPACED_DOT_LINK = Pattern.compile(
            "(?i)" + LABEL + "(?:\\s+\\.\\s*|\\.\\s+)(?:" + SPACED_DOT_TLDS + ")\\b(?!\\.)");
    private static final Pattern EMAIL = Pattern.compile(
            "(?i)\\b[a-z0-9._%+-]+@[a-z0-9.-]+\\.[a-z]{2,24}\\b");
    private static final Pattern IPV4 = Pattern.compile(
            "(?<![\\p{L}\\p{N}])(?:\\d{1,3}\\.){3}\\d{1,3}"
                    + "(?::\\d{1,5})?(?![\\p{L}\\p{N}])");

    private final List<Rule> rules;
    private final String replacement;
    private final Set<String> allowedHosts;

    public SignModerationFilter(
            List<Rule> rules,
            String replacement,
            List<String> allowedHosts
    ) {
        this.rules = List.copyOf(rules == null ? List.of() : rules);
        this.replacement = replacement == null ? "" : replacement;
        Set<String> hosts = new LinkedHashSet<>();
        for (String host : allowedHosts == null ? List.<String>of() : allowedHosts) {
            String canonical = canonicalHost(host);
            if (!canonical.isBlank()) {
                hosts.add(canonical);
            }
        }
        this.allowedHosts = Set.copyOf(hosts);
    }

    public Result filter(String input) {
        String source = input == null ? "" : input;
        List<Hit> hits = new ArrayList<>();
        Normalized normalized = normalize(source);
        for (Rule rule : rules) {
            if (!rule.enabled()) {
                continue;
            }
            if (rule.detection() == Detection.ADVERTISING) {
                advertisingHits(source, rule, hits);
            } else {
                termHits(normalized, rule, hits);
            }
        }
        if (hits.isEmpty()) {
            return new Result(source, List.of());
        }

        hits.sort(Comparator.comparingInt(Hit::start).thenComparingInt(Hit::end));
        List<Span> spans = mergeSpans(hits);
        StringBuilder filtered = new StringBuilder(source.length());
        int cursor = 0;
        for (Span span : spans) {
            filtered.append(source, cursor, span.start());
            filtered.append(replacement);
            cursor = span.end();
        }
        filtered.append(source, cursor, source.length());

        LinkedHashSet<Rule> triggered = new LinkedHashSet<>();
        hits.stream()
                .map(Hit::rule)
                .sorted(Comparator.comparingInt(Rule::priority).reversed())
                .forEach(triggered::add);
        return new Result(clean(filtered.toString()), List.copyOf(triggered));
    }

    private void termHits(Normalized source, Rule rule, List<Hit> output) {
        for (String configured : rule.terms()) {
            String term = normalize(configured).text();
            if (term.isBlank()) {
                continue;
            }
            int from = 0;
            while (from <= source.text().length() - term.length()) {
                int found = source.text().indexOf(term, from);
                if (found < 0) {
                    break;
                }
                int after = found + term.length();
                int sourceStart = source.sourceStart().get(found);
                int sourceEnd = source.sourceEnd().get(after - 1);
                boolean startsWord = sourceStart == 0
                        || !Character.isLetterOrDigit(source.original()
                        .codePointBefore(sourceStart));
                boolean endsWord = sourceEnd == source.original().length()
                        || !Character.isLetterOrDigit(source.original()
                        .codePointAt(sourceEnd));
                if (startsWord && endsWord) {
                    output.add(new Hit(
                            sourceStart,
                            sourceEnd,
                            rule));
                }
                from = found + 1;
            }
        }
    }

    private void advertisingHits(String source, Rule rule, List<Hit> output) {
        addAdvertisingMatches(source, rule, DIRECT_LINK, output, true);
        addAdvertisingMatches(source, rule, BRACKET_DOT_LINK, output, true);
        addAdvertisingMatches(source, rule, WORD_DOT_LINK, output, true);
        addAdvertisingMatches(source, rule, SPACED_DOT_LINK, output, true);
        addAdvertisingMatches(source, rule, EMAIL, output, true);
        Matcher addresses = IPV4.matcher(source);
        while (addresses.find()) {
            if (validIpv4(addresses.group())) {
                output.add(new Hit(addresses.start(), addresses.end(), rule));
            }
        }
    }

    private void addAdvertisingMatches(
            String source,
            Rule rule,
            Pattern pattern,
            List<Hit> output,
            boolean honorAllowedHosts
    ) {
        Matcher matcher = pattern.matcher(source);
        while (matcher.find()) {
            if (!honorAllowedHosts || !allowed(matcher.group())) {
                output.add(new Hit(matcher.start(), matcher.end(), rule));
            }
        }
    }

    private boolean allowed(String candidate) {
        String host = canonicalHost(candidate);
        return allowedHosts.stream().anyMatch(allowed ->
                host.equals(allowed) || host.endsWith("." + allowed));
    }

    private static String canonicalHost(String raw) {
        String host = raw == null ? "" : raw.toLowerCase(Locale.ROOT).trim();
        int at = host.lastIndexOf('@');
        if (at >= 0) {
            host = host.substring(at + 1);
        }
        host = host.replaceAll("(?i)\\[\\s*dot\\s*]|\\(\\s*dot\\s*\\)|\\s+dot\\s+", ".");
        host = host.replaceFirst("^(?:https?://)?(?:www\\.)?", "");
        int slash = host.indexOf('/');
        if (slash >= 0) {
            host = host.substring(0, slash);
        }
        int colon = host.indexOf(':');
        if (colon >= 0) {
            host = host.substring(0, colon);
        }
        return host.replaceAll("[^a-z0-9.-]", "").replaceAll("^\\.+|\\.+$", "");
    }

    private static boolean validIpv4(String candidate) {
        String address = candidate;
        int colon = address.indexOf(':');
        if (colon >= 0) {
            address = address.substring(0, colon);
        }
        String[] octets = address.split("\\.");
        if (octets.length != 4) {
            return false;
        }
        for (String octet : octets) {
            try {
                if (Integer.parseInt(octet) > 255) {
                    return false;
                }
            } catch (NumberFormatException exception) {
                return false;
            }
        }
        return true;
    }

    private static List<Span> mergeSpans(List<Hit> hits) {
        List<Span> merged = new ArrayList<>();
        for (Hit hit : hits) {
            if (merged.isEmpty() || hit.start() > merged.getLast().end()) {
                merged.add(new Span(hit.start(), hit.end()));
                continue;
            }
            Span previous = merged.removeLast();
            merged.add(new Span(previous.start(), Math.max(previous.end(), hit.end())));
        }
        return merged;
    }

    private static String clean(String value) {
        return value.replaceAll("[\\t ]{2,}", " ").trim();
    }

    static String normalizedForTest(String value) {
        return normalize(value).text();
    }

    private static Normalized normalize(String input) {
        String source = input == null ? "" : input;
        StringBuilder text = new StringBuilder();
        List<Integer> starts = new ArrayList<>();
        List<Integer> ends = new ArrayList<>();
        for (int offset = 0; offset < source.length();) {
            int codePoint = source.codePointAt(offset);
            int end = offset + Character.charCount(codePoint);
            String decomposed = Normalizer.normalize(
                    new String(Character.toChars(codePoint)), Normalizer.Form.NFKD);
            for (int partOffset = 0; partOffset < decomposed.length();) {
                int part = decomposed.codePointAt(partOffset);
                partOffset += Character.charCount(part);
                if (Character.getType(part) == Character.NON_SPACING_MARK) {
                    continue;
                }
                int canonical = canonicalCodePoint(Character.toLowerCase(part));
                if (Character.isLetterOrDigit(canonical)) {
                    text.appendCodePoint(canonical);
                    starts.add(offset);
                    ends.add(end);
                }
            }
            offset = end;
        }
        return new Normalized(source, text.toString(),
                List.copyOf(starts), List.copyOf(ends));
    }

    private static int canonicalCodePoint(int value) {
        return switch (value) {
            case '@', '4', '\u0430', '\u03b1' -> 'a';
            case '8', '\u0432', '\u03b2' -> 'b';
            case '\u0441', '\u03f2' -> 'c';
            case '3', '\u0435', '\u03b5', '\u20ac' -> 'e';
            case '6', '9' -> 'g';
            case '1', '!', '|', '\u0456', '\u03b9' -> 'i';
            case '\u043a', '\u03ba' -> 'k';
            case '\u043c', '\u03bc' -> 'm';
            case '0', '\u043e', '\u03bf' -> 'o';
            case '\u0440', '\u03c1' -> 'p';
            case '5', '$' -> 's';
            case '7', '+', '\u0442', '\u03c4' -> 't';
            case '\u0445', '\u03c7' -> 'x';
            case '\u0443', '\u03c5' -> 'y';
            default -> value;
        };
    }

    public enum Detection {
        TERMS,
        ADVERTISING
    }

    public enum Action {
        BAN,
        MUTE
    }

    public record Rule(
            String id,
            boolean enabled,
            int priority,
            Detection detection,
            Action action,
            String template,
            List<String> terms
    ) {
        public Rule {
            id = id == null ? "" : id;
            detection = detection == null ? Detection.TERMS : detection;
            action = action == null ? Action.MUTE : action;
            template = template == null ? "" : template;
            terms = List.copyOf(terms == null ? List.of() : terms);
        }
    }

    public record Result(String filteredText, List<Rule> triggeredRules) {
        public boolean matched() {
            return !triggeredRules.isEmpty();
        }
    }

    private record Normalized(
            String original,
            String text,
            List<Integer> sourceStart,
            List<Integer> sourceEnd
    ) {
    }

    private record Hit(int start, int end, Rule rule) {
    }

    private record Span(int start, int end) {
    }
}
