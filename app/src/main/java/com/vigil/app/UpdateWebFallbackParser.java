package com.vigil.app;

import java.net.MalformedURLException;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Bounded, dependency-free parser for GitHub's rate-limit-free release web endpoints
 * ({@code /releases/expanded_assets/<tag>} and {@code /releases.atom}) used as a fallback
 * when unauthenticated {@code api.github.com} returns HTTP 403 / 429.
 */
final class UpdateWebFallbackParser {
    private static final String GITHUB_ORIGIN = "https://github.com";

    static final class ExpandedApkAsset {
        final String name;
        final String downloadUrl;
        final String sha256;
        final boolean digestConflict;

        ExpandedApkAsset(String name, String downloadUrl, String sha256, boolean digestConflict) {
            this.name = name;
            this.downloadUrl = downloadUrl;
            this.sha256 = sha256;
            this.digestConflict = digestConflict;
        }
    }

    static final class AtomReleaseEntry {
        final String title;
        final String rawMarkdownNotes;

        AtomReleaseEntry(String title, String rawMarkdownNotes) {
            this.title = title;
            this.rawMarkdownNotes = rawMarkdownNotes;
        }
    }

    private static final class RowDigest {
        final String sha256;
        final boolean conflict;

        RowDigest(String sha256, boolean conflict) {
            this.sha256 = sha256;
            this.conflict = conflict;
        }
    }

    private UpdateWebFallbackParser() { }

    /**
     * Parses a GitHub {@code /releases/expanded_assets/<tag>} HTML fragment after stripping
     * HTML comments and script/style raw-text blocks, extracting the trusted APK asset download
     * URL and unambiguous row-scoped {@code sha256:} digest for {@code expectedTagName}.
     */
    static ExpandedApkAsset parseExpandedAssetsHtml(String html, String expectedTagName) {
        if (html == null || html.isEmpty() || expectedTagName == null || expectedTagName.trim().isEmpty()) {
            return null;
        }
        String tag = expectedTagName.trim();
        URL origin;
        try {
            origin = new URL(GITHUB_ORIGIN);
        } catch (MalformedURLException e) {
            return null;
        }

        String sanitized = stripCommentsAndRawTextBlocks(html);
        ExpandedApkAsset fallback = null;
        int pos = 0;
        int len = sanitized.length();
        while (pos < len) {
            int liStart = findOpenTag(sanitized, "li", pos);
            if (liStart < 0) break;
            int tagEnd = findTagClose(sanitized, liStart);
            if (tagEnd < 0) break;
            int contentStart = tagEnd + 1;

            int[] boundary = findNextLiBoundary(sanitized, contentStart);
            int itemEnd = boundary[0];
            pos = boundary[1];

            String itemHtml = sanitized.substring(contentStart, itemEnd);
            ExpandedApkAsset rowAsset = parseAssetListItem(itemHtml, origin, tag);
            if (rowAsset == null) continue;
            if (UpdateChecker.EXPECTED_APK_NAME.equalsIgnoreCase(rowAsset.name)) {
                return rowAsset;
            }
            if (fallback == null) {
                fallback = rowAsset;
            }
        }
        return fallback;
    }

    /** Removes HTML comments and script/style raw-text elements before row/link detection. */
    private static String stripCommentsAndRawTextBlocks(String html) {
        StringBuilder out = new StringBuilder(html.length());
        int i = 0;
        int len = html.length();
        while (i < len) {
            int lt = html.indexOf('<', i);
            if (lt < 0) {
                out.append(html, i, len);
                break;
            }
            out.append(html, i, lt);
            if (html.startsWith("<!--", lt)) {
                int commentEnd = html.indexOf("-->", lt + 4);
                if (commentEnd < 0) break;
                i = commentEnd + 3;
                continue;
            }
            int gt = findTagClose(html, lt);
            if (gt < 0) {
                out.append(html, lt, len);
                break;
            }
            String tag = readOpenTagName(html, lt, gt);
            boolean selfClosing = gt > lt + 1 && html.charAt(gt - 1) == '/';
            if (!selfClosing && ("script".equals(tag) || "style".equals(tag))) {
                int close = findCloseTag(html, tag, gt + 1);
                if (close < 0) break;
                int closeEnd = findTagClose(html, close);
                i = closeEnd >= 0 ? closeEnd + 1 : len;
                continue;
            }
            out.append(html, lt, gt + 1);
            i = gt + 1;
        }
        return out.toString();
    }

    private static String readOpenTagName(String html, int lt, int gt) {
        int nameStart = lt + 1;
        if (nameStart >= gt || html.charAt(nameStart) == '/') return "";
        while (nameStart < gt && Character.isWhitespace(html.charAt(nameStart))) nameStart++;
        int nameEnd = nameStart;
        while (nameEnd < gt && isTagNameChar(html.charAt(nameEnd))) nameEnd++;
        return nameEnd > nameStart ? html.substring(nameStart, nameEnd).toLowerCase(Locale.ROOT) : "";
    }

    /** Returns {itemEnd, nextPos} by scanning forward once from {@code fromIndex}. */
    private static int[] findNextLiBoundary(String html, int fromIndex) {
        int len = html.length();
        int i = fromIndex;
        while (i < len) {
            int lt = html.indexOf('<', i);
            if (lt < 0) {
                return new int[]{len, len};
            }
            if (html.startsWith("<!--", lt)) {
                int commentEnd = html.indexOf("-->", lt + 4);
                if (commentEnd < 0) {
                    return new int[]{len, len};
                }
                i = commentEnd + 3;
                continue;
            }
            if (lt + 4 < len && html.regionMatches(true, lt, "</li", 0, 4)) {
                int after = lt + 4;
                while (after < len && Character.isWhitespace(html.charAt(after))) {
                    after++;
                }
                if (after < len && html.charAt(after) == '>') {
                    return new int[]{lt, after + 1};
                }
            }
            if (lt + 3 < len && html.regionMatches(true, lt, "<li", 0, 3)) {
                char next = html.charAt(lt + 3);
                if (next == '>' || next == '/' || Character.isWhitespace(next)) {
                    return new int[]{lt, lt};
                }
            }
            i = lt + 1;
        }
        return new int[]{len, len};
    }

    private static ExpandedApkAsset parseAssetListItem(String itemHtml, URL origin, String expectedTag) {
        String matchedName = null;
        String matchedUrl = null;
        Set<String> allRowLinks = new LinkedHashSet<>();

        int pos = 0;
        int len = itemHtml.length();
        while (pos < len) {
            int aStart = findOpenTag(itemHtml, "a", pos);
            if (aStart < 0) break;
            int aEnd = findTagClose(itemHtml, aStart);
            if (aEnd < 0) break;
            pos = aEnd + 1;

            String rawHref = extractAttribute(itemHtml, aStart, aEnd, "href");
            if (rawHref == null) continue;
            String href = decodeHtmlEntities(rawHref).trim();
            if (href.isEmpty()) continue;

            URL resolved;
            try {
                resolved = new URL(origin, href);
            } catch (MalformedURLException e) {
                allRowLinks.add(href);
                continue;
            }
            String fullUrl = resolved.toExternalForm();
            allRowLinks.add(fullUrl);
            if (!UpdateInstaller.isTrustedReleaseDownloadUrl(fullUrl)) {
                continue;
            }
            String[] segments;
            try {
                String rawPath = resolved.toURI().getRawPath();
                if (rawPath == null) continue;
                segments = rawPath.split("/", -1);
            } catch (URISyntaxException e) {
                continue;
            }
            // Exact segments: "", "qhsailing", "vigil", "releases", "download", "<tag>", "<file.apk>"
            if (segments.length != 7 || !expectedTag.equals(segments[5])) {
                continue;
            }
            String fileName = segments[6];
            if (matchedUrl == null || UpdateChecker.EXPECTED_APK_NAME.equalsIgnoreCase(fileName)) {
                matchedName = fileName;
                matchedUrl = fullUrl;
            }
        }

        if (matchedUrl == null) {
            return null;
        }
        // Only bind a row-scoped sha256 digest when the <li> exclusively references this single asset.
        if (allRowLinks.size() != 1) {
            return new ExpandedApkAsset(matchedName, matchedUrl, null, false);
        }
        RowDigest rowDigest = extractRowSha256Digest(itemHtml);
        return new ExpandedApkAsset(matchedName, matchedUrl, rowDigest.sha256, rowDigest.conflict);
    }

    /**
     * Scans visible text nodes and GitHub's {@code <clipboard-copy value="sha256:...">} controls
     * within a single asset row, failing closed with {@code conflict=true} if two distinct digests
     * appear in the same row.
     */
    private static RowDigest extractRowSha256Digest(String cleanItemHtml) {
        if (cleanItemHtml == null || cleanItemHtml.length() < 71) {
            return new RowDigest(null, false);
        }
        Set<String> digests = new LinkedHashSet<>();
        int scriptDepth = 0;
        int styleDepth = 0;
        int i = 0;
        int len = cleanItemHtml.length();
        while (i < len) {
            int lt = cleanItemHtml.indexOf('<', i);
            if (lt < 0) {
                if (scriptDepth == 0 && styleDepth == 0) {
                    if (collectSha256Tokens(decodeHtmlEntities(cleanItemHtml.substring(i)), digests)) {
                        return new RowDigest(null, true);
                    }
                }
                break;
            }
            if (lt > i && scriptDepth == 0 && styleDepth == 0) {
                if (collectSha256Tokens(decodeHtmlEntities(cleanItemHtml.substring(i, lt)), digests)) {
                    return new RowDigest(null, true);
                }
            }
            int gt = findTagClose(cleanItemHtml, lt);
            if (gt < 0) break;

            int nameStart = lt + 1;
            boolean closing = false;
            if (nameStart < gt && cleanItemHtml.charAt(nameStart) == '/') {
                closing = true;
                nameStart++;
            }
            while (nameStart < gt && Character.isWhitespace(cleanItemHtml.charAt(nameStart))) {
                nameStart++;
            }
            int nameEnd = nameStart;
            while (nameEnd < gt && isTagNameChar(cleanItemHtml.charAt(nameEnd))) {
                nameEnd++;
            }
            String tag = nameEnd > nameStart
                    ? cleanItemHtml.substring(nameStart, nameEnd).toLowerCase(Locale.ROOT)
                    : "";
            boolean selfClosing = gt > lt + 1 && cleanItemHtml.charAt(gt - 1) == '/';
            if ("script".equals(tag) && !selfClosing) {
                scriptDepth = closing ? Math.max(0, scriptDepth - 1) : scriptDepth + 1;
            } else if ("style".equals(tag) && !selfClosing) {
                styleDepth = closing ? Math.max(0, styleDepth - 1) : styleDepth + 1;
            } else if (scriptDepth == 0 && styleDepth == 0 && !closing && "clipboard-copy".equals(tag)) {
                String rawVal = extractAttribute(cleanItemHtml, lt, gt, "value");
                if (rawVal != null) {
                    String parsed = UpdateInstaller.parseAssetSha256Digest(decodeHtmlEntities(rawVal));
                    if (parsed != null) {
                        digests.add(parsed);
                        if (digests.size() > 1) {
                            return new RowDigest(null, true);
                        }
                    }
                }
            }
            i = gt + 1;
        }
        return new RowDigest(digests.size() == 1 ? digests.iterator().next() : null, false);
    }

    /** Collects sha256:<64-hex> tokens into {@code digests}; returns {@code true} on conflict. */
    private static boolean collectSha256Tokens(String text, Set<String> digests) {
        if (text == null || text.length() < 71) return false;
        int len = text.length();
        for (int i = 0; i <= len - 71; i++) {
            if (!text.regionMatches(true, i, "sha256:", 0, 7)) continue;
            if (i > 0 && isAsciiAlphaNumOrUnderscore(text.charAt(i - 1))) continue;
            int hexStart = i + 7;
            int hexEnd = hexStart + 64;
            if (hexEnd < len && isAsciiHex(text.charAt(hexEnd))) continue;
            boolean valid = true;
            for (int j = hexStart; j < hexEnd; j++) {
                if (!isAsciiHex(text.charAt(j))) {
                    valid = false;
                    break;
                }
            }
            if (valid) {
                digests.add(text.substring(hexStart, hexEnd).toLowerCase(Locale.ROOT));
                if (digests.size() > 1) {
                    return true;
                }
                i = hexEnd - 1;
            }
        }
        return false;
    }

    /**
     * Parses GitHub's {@code /releases.atom} feed structurally and extracts the title and
     * Markdown-formatted release notes from the {@code <entry>} whose direct-child canonical
     * Atom {@code <link>} matches {@code expectedTagName}.
     */
    static AtomReleaseEntry parseReleaseAtomFeed(String atomXml, String expectedTagName) {
        if (atomXml == null || atomXml.isEmpty()
                || expectedTagName == null || expectedTagName.trim().isEmpty()) {
            return null;
        }
        String tag = expectedTagName.trim();
        String expectedTagUrl = UpdateChecker.RELEASES_URL + "/tag/" + tag;
        String expectedTagPath = "/qhsailing/vigil/releases/tag/" + tag;

        int pos = 0;
        int len = atomXml.length();
        while (pos < len) {
            int lt = atomXml.indexOf('<', pos);
            if (lt < 0) break;
            if (atomXml.startsWith("<!--", lt)) {
                int end = atomXml.indexOf("-->", lt + 4);
                if (end < 0) break;
                pos = end + 3;
                continue;
            }
            if (atomXml.startsWith("<![CDATA[", lt)) {
                int end = atomXml.indexOf("]]>", lt + 9);
                if (end < 0) break;
                pos = end + 3;
                continue;
            }
            if (atomXml.startsWith("<?", lt)) {
                int end = atomXml.indexOf("?>", lt + 2);
                if (end < 0) break;
                pos = end + 2;
                continue;
            }
            int openEnd = findTagClose(atomXml, lt);
            if (openEnd < 0) break;
            String localName = localXmlTagName(atomXml, lt, openEnd);
            boolean selfClosing = openEnd > lt + 1 && atomXml.charAt(openEnd - 1) == '/';
            if (!"entry".equals(localName) || selfClosing) {
                pos = openEnd + 1;
                continue;
            }
            int closeEntry = findMatchingXmlCloseTag(atomXml, "entry", openEnd + 1);
            if (closeEntry < 0) break;
            String entryXml = atomXml.substring(openEnd + 1, closeEntry);
            int closeEnd = findTagClose(atomXml, closeEntry);
            pos = closeEnd >= 0 ? closeEnd + 1 : len;

            AtomReleaseEntry parsed = parseAtomEntryDirectChildren(
                    entryXml, tag, expectedTagUrl, expectedTagPath);
            if (parsed != null) {
                return parsed;
            }
        }
        return null;
    }

    /**
     * Scans only direct child elements of an Atom {@code <entry>}, skipping comments, CDATA,
     * and nested subtrees (such as inline XHTML inside {@code <content>}).
     */
    private static AtomReleaseEntry parseAtomEntryDirectChildren(String entryXml, String tag,
            String expectedTagUrl, String expectedTagPath) {
        boolean matchedCanonical = false;
        boolean sawConflictingTagLink = false;
        String title = null;
        String contentNotes = null;

        int i = 0;
        int len = entryXml.length();
        while (i < len) {
            int lt = entryXml.indexOf('<', i);
            if (lt < 0) break;
            if (entryXml.startsWith("<!--", lt)) {
                int end = entryXml.indexOf("-->", lt + 4);
                if (end < 0) break;
                i = end + 3;
                continue;
            }
            if (entryXml.startsWith("<![CDATA[", lt)) {
                int end = entryXml.indexOf("]]>", lt + 9);
                if (end < 0) break;
                i = end + 3;
                continue;
            }
            if (entryXml.startsWith("<?", lt)) {
                int end = entryXml.indexOf("?>", lt + 2);
                if (end < 0) break;
                i = end + 2;
                continue;
            }
            int gt = findTagClose(entryXml, lt);
            if (gt < 0) break;
            if (lt + 1 < gt && entryXml.charAt(lt + 1) == '/') {
                i = gt + 1;
                continue;
            }

            String localName = localXmlTagName(entryXml, lt, gt);
            boolean selfClosing = gt > lt + 1 && entryXml.charAt(gt - 1) == '/';
            int closeStart = -1;
            int nextPos;
            if (selfClosing || localName.isEmpty()) {
                nextPos = gt + 1;
            } else {
                closeStart = findMatchingXmlCloseTag(entryXml, localName, gt + 1);
                if (closeStart < 0) break;
                int closeEnd = findTagClose(entryXml, closeStart);
                nextPos = closeEnd >= 0 ? closeEnd + 1 : len;
            }

            if ("link".equals(localName)) {
                String rawRel = extractAttribute(entryXml, lt, gt, "rel");
                String rel = rawRel == null ? "" : decodeHtmlEntities(rawRel).trim().toLowerCase(Locale.ROOT);
                if (rel.isEmpty() || "alternate".equals(rel)) {
                    String rawHref = extractAttribute(entryXml, lt, gt, "href");
                    if (rawHref != null) {
                        String href = decodeHtmlEntities(rawHref).trim();
                        if (expectedTagUrl.equals(href) || expectedTagPath.equals(href)) {
                            matchedCanonical = true;
                        } else if (href.contains("/releases/tag/")) {
                            sawConflictingTagLink = true;
                        }
                    }
                }
            } else if ("title".equals(localName) && title == null) {
                String inner = closeStart >= 0 ? entryXml.substring(gt + 1, closeStart) : "";
                title = unwrapXmlText(inner).trim();
            } else if ("content".equals(localName) && contentNotes == null) {
                String typeAttr = extractAttribute(entryXml, lt, gt, "type");
                String type = typeAttr == null ? "" : decodeHtmlEntities(typeAttr).trim().toLowerCase(Locale.ROOT);
                String inner = closeStart >= 0 ? entryXml.substring(gt + 1, closeStart) : "";
                if ("xhtml".equals(type)) {
                    contentNotes = htmlReleaseNotesToMarkdown(inner);
                } else if ("html".equals(type)) {
                    contentNotes = htmlReleaseNotesToMarkdown(unwrapXmlText(inner));
                } else {
                    contentNotes = unwrapXmlText(inner).replace("\r\n", "\n").replace('\r', '\n').trim();
                }
            }
            i = nextPos;
        }

        if (!matchedCanonical || sawConflictingTagLink) {
            return null;
        }
        String resolvedTitle = (title == null || title.isEmpty()) ? tag : title;
        return new AtomReleaseEntry(resolvedTitle, contentNotes == null ? "" : contentNotes);
    }

    /** Finds the matching XML closing tag for {@code expectedLocalName}, tracking nesting depth. */
    private static int findMatchingXmlCloseTag(String xml, String expectedLocalName, int fromIndex) {
        int depth = 0;
        int i = fromIndex;
        int len = xml.length();
        while (i < len) {
            int lt = xml.indexOf('<', i);
            if (lt < 0) return -1;
            if (xml.startsWith("<!--", lt)) {
                int end = xml.indexOf("-->", lt + 4);
                if (end < 0) return -1;
                i = end + 3;
                continue;
            }
            if (xml.startsWith("<![CDATA[", lt)) {
                int end = xml.indexOf("]]>", lt + 9);
                if (end < 0) return -1;
                i = end + 3;
                continue;
            }
            if (xml.startsWith("<?", lt)) {
                int end = xml.indexOf("?>", lt + 2);
                if (end < 0) return -1;
                i = end + 2;
                continue;
            }
            int gt = findTagClose(xml, lt);
            if (gt < 0) return -1;
            boolean closing = lt + 1 < gt && xml.charAt(lt + 1) == '/';
            boolean selfClosing = !closing && gt > lt + 1 && xml.charAt(gt - 1) == '/';
            String localName = localXmlTagName(xml, lt, gt);
            if (closing) {
                if (depth == 0) {
                    if (expectedLocalName.equals(localName)) {
                        return lt;
                    }
                    return -1;
                }
                depth--;
            } else if (!selfClosing && !localName.isEmpty()) {
                depth++;
            }
            i = gt + 1;
        }
        return -1;
    }

    private static String localXmlTagName(String xml, int lt, int gt) {
        int start = lt + 1;
        if (start < gt && xml.charAt(start) == '/') start++;
        while (start < gt && Character.isWhitespace(xml.charAt(start))) start++;
        int end = start;
        while (end < gt && isTagNameChar(xml.charAt(end))) end++;
        if (end <= start) return "";
        String full = xml.substring(start, end);
        int colon = full.lastIndexOf(':');
        return (colon >= 0 ? full.substring(colon + 1) : full).toLowerCase(Locale.ROOT);
    }

    private static String unwrapXmlText(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String trimmed = raw.trim();
        if (trimmed.startsWith("<![CDATA[") && trimmed.endsWith("]]>") && trimmed.length() >= 12) {
            return trimmed.substring(9, trimmed.length() - 3);
        }
        return decodeHtmlEntities(raw);
    }

    /**
     * Converts GitHub's rendered HTML release notes back to clean Markdown compatible with both
     * {@link ReleaseNotesMarkdown} and {@link UpdateInstaller#resolveReleaseApkSha256Detailed}.
     */
    static String htmlReleaseNotesToMarkdown(String html) {
        if (html == null || html.isEmpty()) return "";

        StringBuilder out = new StringBuilder(html.length());
        boolean inPre = false;
        int scriptDepth = 0;
        int styleDepth = 0;
        String pendingLinkHref = null;
        StringBuilder linkBuffer = null;

        int i = 0;
        int len = html.length();
        while (i < len) {
            int lt = html.indexOf('<', i);
            if (lt < 0) {
                if (scriptDepth == 0 && styleDepth == 0) {
                    appendHtmlText(out, linkBuffer, html.substring(i), inPre);
                }
                break;
            }
            if (lt > i && scriptDepth == 0 && styleDepth == 0) {
                appendHtmlText(out, linkBuffer, html.substring(i, lt), inPre);
            }

            if (html.startsWith("<!--", lt)) {
                int commentEnd = html.indexOf("-->", lt + 4);
                if (commentEnd < 0) break;
                i = commentEnd + 3;
                continue;
            }

            int gt = findTagClose(html, lt);
            if (gt < 0) {
                if (scriptDepth == 0 && styleDepth == 0) {
                    appendHtmlText(out, linkBuffer, html.substring(lt), inPre);
                }
                break;
            }

            int nameStart = lt + 1;
            boolean closing = false;
            if (nameStart < gt && html.charAt(nameStart) == '/') {
                closing = true;
                nameStart++;
            }
            while (nameStart < gt && Character.isWhitespace(html.charAt(nameStart))) {
                nameStart++;
            }
            int nameEnd = nameStart;
            while (nameEnd < gt && isTagNameChar(html.charAt(nameEnd))) {
                nameEnd++;
            }
            String tag = nameEnd > nameStart
                    ? html.substring(nameStart, nameEnd).toLowerCase(Locale.ROOT)
                    : "";
            boolean selfClosing = gt > lt + 1 && html.charAt(gt - 1) == '/';
            i = gt + 1;

            if (tag.isEmpty()) {
                continue;
            }
            if ("script".equals(tag)) {
                if (!selfClosing) {
                    scriptDepth = closing ? Math.max(0, scriptDepth - 1) : scriptDepth + 1;
                }
                continue;
            }
            if ("style".equals(tag)) {
                if (!selfClosing) {
                    styleDepth = closing ? Math.max(0, styleDepth - 1) : styleDepth + 1;
                }
                continue;
            }
            if (scriptDepth > 0 || styleDepth > 0) {
                continue;
            }

            if ("pre".equals(tag)) {
                if (!closing && !inPre) {
                    if (pendingLinkHref != null) {
                        flushPendingLink(out, pendingLinkHref, linkBuffer);
                        pendingLinkHref = null;
                        linkBuffer = null;
                    }
                    ensureBlankLine(out);
                    out.append("```\n");
                    inPre = true;
                } else if (closing && inPre) {
                    ensureNewline(out);
                    out.append("```\n\n");
                    inPre = false;
                }
                continue;
            }

            if (inPre) {
                if ("br".equals(tag) && !closing) {
                    out.append('\n');
                }
                continue;
            }

            if (tag.length() == 2 && tag.charAt(0) == 'h' && tag.charAt(1) >= '1' && tag.charAt(1) <= '6') {
                int level = tag.charAt(1) - '0';
                if (!closing) {
                    ensureBlankLine(out);
                    for (int h = 0; h < level; h++) out.append('#');
                    out.append(' ');
                } else {
                    ensureBlankLine(out);
                }
            } else if ("li".equals(tag)) {
                if (!closing) {
                    ensureNewline(out);
                    out.append("- ");
                } else {
                    ensureNewline(out);
                }
            } else if ("ul".equals(tag) || "ol".equals(tag)) {
                ensureBlankLine(out);
            } else if ("p".equals(tag)) {
                if (!closing) {
                    if (!endsWithBlockPrefix(out)) {
                        ensureBlankLine(out);
                    }
                } else {
                    ensureBlankLine(out);
                }
            } else if ("div".equals(tag)) {
                if (!closing) {
                    if (!endsWithBlockPrefix(out)) {
                        ensureNewline(out);
                    }
                } else {
                    ensureNewline(out);
                }
            } else if ("br".equals(tag) && !closing) {
                if (linkBuffer != null) {
                    linkBuffer.append(' ');
                } else {
                    out.append('\n');
                }
            } else if ("hr".equals(tag) && !closing) {
                ensureBlankLine(out);
                out.append("---\n\n");
            } else if ("blockquote".equals(tag)) {
                if (!closing) {
                    ensureBlankLine(out);
                    out.append("> ");
                } else {
                    ensureBlankLine(out);
                }
            } else if ("code".equals(tag)) {
                appendInline(out, linkBuffer, "`");
            } else if ("strong".equals(tag) || "b".equals(tag)) {
                appendInline(out, linkBuffer, "**");
            } else if ("em".equals(tag) || "i".equals(tag)) {
                appendInline(out, linkBuffer, "*");
            } else if ("del".equals(tag) || "s".equals(tag)) {
                appendInline(out, linkBuffer, "~~");
            } else if ("a".equals(tag)) {
                if (!closing && !selfClosing) {
                    if (pendingLinkHref != null) {
                        flushPendingLink(out, pendingLinkHref, linkBuffer);
                        pendingLinkHref = null;
                        linkBuffer = null;
                    }
                    String rawHref = extractAttribute(html, lt, gt, "href");
                    if (rawHref != null) {
                        String href = decodeHtmlEntities(rawHref).trim();
                        if (UpdateChecker.isSafeExternalHttpsUrl(href)) {
                            pendingLinkHref = href;
                            linkBuffer = new StringBuilder();
                        }
                    }
                } else if (closing && pendingLinkHref != null) {
                    flushPendingLink(out, pendingLinkHref, linkBuffer);
                    pendingLinkHref = null;
                    linkBuffer = null;
                }
            }
        }

        if (pendingLinkHref != null) {
            flushPendingLink(out, pendingLinkHref, linkBuffer);
        }
        if (inPre) {
            ensureNewline(out);
            out.append("```");
        }
        return normalizeMarkdownOutput(out.toString());
    }

    private static void appendInline(StringBuilder out, StringBuilder linkBuffer, String token) {
        if (linkBuffer != null) {
            linkBuffer.append(token);
        } else {
            out.append(token);
        }
    }

    private static void flushPendingLink(StringBuilder out, String href, StringBuilder linkBuffer) {
        String label = linkBuffer == null ? "" : linkBuffer.toString().trim();
        if (!label.isEmpty() && !label.equals(href)) {
            out.append('[').append(label).append("](").append(href).append(')');
        } else {
            out.append(href);
        }
    }

    private static void appendHtmlText(StringBuilder out, StringBuilder linkBuffer, String raw, boolean inPre) {
        if (raw == null || raw.isEmpty()) return;
        String decoded = decodeHtmlEntities(raw);
        if (inPre) {
            out.append(decoded.replace("\r\n", "\n").replace('\r', '\n'));
            return;
        }
        StringBuilder target = linkBuffer != null ? linkBuffer : out;
        boolean lastWasSpace = target.length() == 0
                || target.charAt(target.length() - 1) == '\n'
                || target.charAt(target.length() - 1) == ' ';
        for (int i = 0; i < decoded.length(); i++) {
            char ch = decoded.charAt(i);
            if (ch == '\r' || ch == '\n' || ch == '\t' || ch == ' ') {
                if (!lastWasSpace) {
                    target.append(' ');
                    lastWasSpace = true;
                }
            } else {
                target.append(ch);
                lastWasSpace = false;
            }
        }
    }

    private static boolean endsWithBlockPrefix(StringBuilder out) {
        int len = out.length();
        if (len == 0) return true;
        if (len >= 2 && out.charAt(len - 1) == ' ') {
            char prev = out.charAt(len - 2);
            if (prev == '-' || prev == '>' || prev == '#') {
                return len == 2 || out.charAt(len - 3) == '\n' || prev == '#';
            }
        }
        return false;
    }

    private static void ensureNewline(StringBuilder out) {
        trimTrailingSpaces(out);
        int len = out.length();
        if (len > 0 && out.charAt(len - 1) != '\n') {
            out.append('\n');
        }
    }

    private static void ensureBlankLine(StringBuilder out) {
        trimTrailingSpaces(out);
        int len = out.length();
        if (len == 0) return;
        if (out.charAt(len - 1) != '\n') {
            out.append("\n\n");
        } else if (len < 2 || out.charAt(len - 2) != '\n') {
            out.append('\n');
        }
    }

    private static void trimTrailingSpaces(StringBuilder out) {
        while (out.length() > 0 && out.charAt(out.length() - 1) == ' ') {
            out.setLength(out.length() - 1);
        }
    }

    private static String normalizeMarkdownOutput(String raw) {
        String normalized = raw.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);
        StringBuilder clean = new StringBuilder(normalized.length());
        boolean inCodeFence = false;
        int blankRun = 0;
        for (String line : lines) {
            String trimmedLine = line.trim();
            if (trimmedLine.startsWith("```")) {
                inCodeFence = !inCodeFence;
                if (clean.length() > 0) clean.append('\n');
                clean.append(trimmedLine);
                blankRun = 0;
                continue;
            }
            if (inCodeFence) {
                if (clean.length() > 0) clean.append('\n');
                clean.append(rtrim(line));
                blankRun = 0;
                continue;
            }
            if (trimmedLine.isEmpty()) {
                if (clean.length() > 0 && blankRun == 0) {
                    clean.append('\n');
                    blankRun = 1;
                }
            } else {
                if (clean.length() > 0) clean.append('\n');
                clean.append(rtrim(line));
                blankRun = 0;
            }
        }
        return clean.toString().trim();
    }

    private static String rtrim(String line) {
        int end = line.length();
        while (end > 0 && line.charAt(end - 1) == ' ') {
            end--;
        }
        return line.substring(0, end);
    }

    /** Single-pass, strictly O(N) HTML/XML entity decoder; never double-decodes nested strings. */
    static String decodeHtmlEntities(String input) {
        if (input == null || input.indexOf('&') < 0) return input == null ? "" : input;
        int len = input.length();
        StringBuilder out = new StringBuilder(len);
        int i = 0;
        while (i < len) {
            char ch = input.charAt(i);
            if (ch != '&') {
                out.append(ch);
                i++;
                continue;
            }
            // Bounded 12-character lookahead prevents O(n^2) scanning on inputs without semicolons.
            int semi = -1;
            int maxSemi = Math.min(len - 1, i + 12);
            for (int k = i + 1; k <= maxSemi; k++) {
                char c = input.charAt(k);
                if (c == ';') {
                    semi = k;
                    break;
                }
                if (c == '&' || Character.isWhitespace(c)) {
                    break;
                }
            }
            if (semi > i + 1) {
                String entity = input.substring(i + 1, semi);
                String decoded = decodeEntity(entity);
                if (decoded != null) {
                    out.append(decoded);
                    i = semi + 1;
                    continue;
                }
            }
            out.append('&');
            i++;
        }
        return out.toString();
    }

    private static String decodeEntity(String entity) {
        if (entity.isEmpty()) return null;
        if (entity.charAt(0) == '#') {
            if (entity.length() < 2) return null;
            try {
                int codePoint;
                if (entity.charAt(1) == 'x' || entity.charAt(1) == 'X') {
                    if (entity.length() < 3) return null;
                    codePoint = Integer.parseInt(entity.substring(2), 16);
                } else {
                    codePoint = Integer.parseInt(entity.substring(1), 10);
                }
                if (codePoint > 0 && Character.isValidCodePoint(codePoint)
                        && (codePoint < 0xD800 || codePoint > 0xDFFF)) {
                    return new String(Character.toChars(codePoint));
                }
            } catch (NumberFormatException ignored) {
                return null;
            }
            return null;
        }
        switch (entity) {
            case "amp": return "&";
            case "lt": return "<";
            case "gt": return ">";
            case "quot": return "\"";
            case "apos": return "'";
            case "nbsp": return " ";
            default: return null;
        }
    }

    private static int findOpenTag(String text, String tagName, int fromIndex) {
        int len = text.length();
        int tagLen = tagName.length();
        int pos = fromIndex;
        while (pos < len) {
            int lt = text.indexOf('<', pos);
            if (lt < 0 || lt + 1 + tagLen >= len) return -1;
            if (text.regionMatches(true, lt + 1, tagName, 0, tagLen)) {
                char next = text.charAt(lt + 1 + tagLen);
                if (next == '>' || next == '/' || Character.isWhitespace(next)) {
                    return lt;
                }
            }
            pos = lt + 1;
        }
        return -1;
    }

    private static int findCloseTag(String text, String tagName, int fromIndex) {
        int len = text.length();
        int tagLen = tagName.length();
        int pos = fromIndex;
        while (pos < len) {
            int lt = text.indexOf("</", pos);
            if (lt < 0 || lt + 2 + tagLen >= len) return -1;
            if (text.regionMatches(true, lt + 2, tagName, 0, tagLen)) {
                int after = lt + 2 + tagLen;
                while (after < len && Character.isWhitespace(text.charAt(after))) {
                    after++;
                }
                if (after < len && text.charAt(after) == '>') {
                    return lt;
                }
            }
            pos = lt + 2;
        }
        return -1;
    }

    private static int findTagClose(String text, int openLt) {
        char quote = 0;
        int len = text.length();
        for (int i = openLt + 1; i < len; i++) {
            char ch = text.charAt(i);
            if (quote != 0) {
                if (ch == quote) quote = 0;
            } else if (ch == '"' || ch == '\'') {
                quote = ch;
            } else if (ch == '>') {
                return i;
            }
        }
        return -1;
    }

    private static String extractAttribute(String text, int tagStart, int tagEnd, String attrName) {
        int i = tagStart + 1;
        while (i < tagEnd && isTagNameChar(text.charAt(i))) i++;
        while (i < tagEnd) {
            while (i < tagEnd && (Character.isWhitespace(text.charAt(i)) || text.charAt(i) == '/')) {
                i++;
            }
            if (i >= tagEnd) break;
            int nameStart = i;
            while (i < tagEnd && isAttrNameChar(text.charAt(i))) i++;
            String name = text.substring(nameStart, i);
            while (i < tagEnd && Character.isWhitespace(text.charAt(i))) i++;
            String value = null;
            if (i < tagEnd && text.charAt(i) == '=') {
                i++;
                while (i < tagEnd && Character.isWhitespace(text.charAt(i))) i++;
                if (i < tagEnd && (text.charAt(i) == '"' || text.charAt(i) == '\'')) {
                    char quote = text.charAt(i++);
                    int valStart = i;
                    while (i < tagEnd && text.charAt(i) != quote) i++;
                    value = text.substring(valStart, i);
                    if (i < tagEnd) i++;
                } else {
                    int valStart = i;
                    while (i < tagEnd && !Character.isWhitespace(text.charAt(i))
                            && text.charAt(i) != '>'
                            && !(text.charAt(i) == '/' && i + 1 == tagEnd)) {
                        i++;
                    }
                    value = text.substring(valStart, i);
                }
            }
            if (name.equalsIgnoreCase(attrName)) {
                return value;
            }
            if (i == nameStart) {
                i++;
            }
        }
        return null;
    }

    private static boolean isTagNameChar(char ch) {
        return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')
                || (ch >= '0' && ch <= '9') || ch == ':' || ch == '-' || ch == '_';
    }

    private static boolean isAttrNameChar(char ch) {
        return isTagNameChar(ch) || ch == '.';
    }

    private static boolean isAsciiAlphaNumOrUnderscore(char ch) {
        return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')
                || (ch >= '0' && ch <= '9') || ch == '_';
    }

    private static boolean isAsciiHex(char ch) {
        return (ch >= '0' && ch <= '9')
                || (ch >= 'a' && ch <= 'f')
                || (ch >= 'A' && ch <= 'F');
    }
}
