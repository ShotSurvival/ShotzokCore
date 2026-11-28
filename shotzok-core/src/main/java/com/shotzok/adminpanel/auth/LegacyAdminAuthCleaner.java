package com.shotzok.adminpanel.auth;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class LegacyAdminAuthCleaner {
    private static final Pattern LINE_PATTERN =
            Pattern.compile(".*?(?:\\r\\n|\\n|\\r|$)", Pattern.DOTALL);

    String remove(String raw, Set<String> presentPaths) throws IOException {
        List<Line> lines = lines(raw);
        List<Span> spans = new ArrayList<>();

        if (presentPaths.contains("staff")) {
            int staff = findKey(lines, 0, lines.size(), 0, "staff");
            spans.add(span(lines, staff, 0));
        }

        boolean hasSecurityPaths = presentPaths.stream()
                .anyMatch(path -> path.startsWith("security."));
        if (hasSecurityPaths) {
            int security = findKey(lines, 0, lines.size(), 0, "security");
            Span securityBlock = span(lines, security, 0);
            int childIndent = firstChildIndent(
                    lines, security + 1, securityBlock.endExclusive());
            for (String path : List.of(
                    "security.allowed-staff-uuids",
                    "security.allowed-staff",
                    "security.reset-keys")) {
                if (!presentPaths.contains(path)) {
                    continue;
                }
                String key = path.substring(path.indexOf('.') + 1);
                int child = findKey(
                        lines,
                        security + 1,
                        securityBlock.endExclusive(),
                        childIndent,
                        key);
                spans.add(span(lines, child, childIndent));
            }
        }

        spans.sort(Comparator.comparingInt(Span::start));
        ensureNoOverlap(spans);
        Set<Integer> removed = new HashSet<>();
        for (Span span : spans) {
            for (int index = span.start(); index < span.endExclusive(); index++) {
                removed.add(index);
            }
        }
        StringBuilder cleaned = new StringBuilder(raw.length());
        for (int index = 0; index < lines.size(); index++) {
            if (!removed.contains(index)) {
                cleaned.append(lines.get(index).raw());
            }
        }
        return cleaned.toString();
    }

    private static int findKey(
            List<Line> lines,
            int start,
            int end,
            int indent,
            String key
    ) throws IOException {
        int found = -1;
        String prefix = " ".repeat(indent) + key + ":";
        for (int index = start; index < end; index++) {
            String content = lines.get(index).content();
            if (content.startsWith(prefix)
                    && (content.length() == prefix.length()
                    || Character.isWhitespace(content.charAt(prefix.length()))
                    || content.charAt(prefix.length()) == '#')) {
                if (found >= 0) {
                    throw new IOException(
                            "Legacy authentication path is ambiguous.");
                }
                found = index;
            }
        }
        if (found < 0) {
            throw new IOException(
                    "Validated legacy authentication path was not found.");
        }
        return found;
    }

    private static Span span(List<Line> lines, int start, int indent) {
        int lastIncluded = start;
        for (int index = start + 1; index < lines.size(); index++) {
            Line line = lines.get(index);
            if (line.blank()) {
                continue;
            }
            if (line.indent() <= indent) {
                break;
            }
            lastIncluded = index;
        }
        return new Span(start, lastIncluded + 1);
    }

    private static int firstChildIndent(
            List<Line> lines,
            int start,
            int end
    ) throws IOException {
        for (int index = start; index < end; index++) {
            Line line = lines.get(index);
            if (!line.blank() && !line.comment()) {
                if (line.indent() <= 0) {
                    break;
                }
                return line.indent();
            }
        }
        throw new IOException("Legacy security mapping has no readable children.");
    }

    private static List<Line> lines(String raw) {
        List<Line> lines = new ArrayList<>();
        Matcher matcher = LINE_PATTERN.matcher(raw);
        while (matcher.find()) {
            String value = matcher.group();
            if (value.isEmpty()) {
                break;
            }
            lines.add(new Line(value));
        }
        return lines;
    }

    private static void ensureNoOverlap(List<Span> spans) throws IOException {
        int previousEnd = -1;
        for (Span span : spans) {
            if (span.start() < previousEnd) {
                throw new IOException(
                        "Legacy authentication cleanup spans overlap.");
            }
            previousEnd = span.endExclusive();
        }
    }

    private record Span(int start, int endExclusive) {
    }

    private record Line(String raw, String content, int indent) {
        Line(String raw) {
            this(raw, content(raw), indentation(content(raw)));
        }

        boolean blank() {
            return content.isBlank();
        }

        boolean comment() {
            return content.stripLeading().startsWith("#");
        }

        private static String content(String raw) {
            int end = raw.length();
            while (end > 0) {
                char character = raw.charAt(end - 1);
                if (character != '\r' && character != '\n') {
                    break;
                }
                end--;
            }
            return raw.substring(0, end);
        }

        private static int indentation(String content) {
            int indentation = 0;
            while (indentation < content.length()
                    && content.charAt(indentation) == ' ') {
                indentation++;
            }
            return indentation;
        }
    }
}
