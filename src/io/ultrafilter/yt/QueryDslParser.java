package io.ultrafilter.yt;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses Google-style + ultra-advanced inline search DSL directly into a FilterSpec.
 *
 * Examples:
 *   rust "async runtime" title:tokio desc:github #rustlang -shorts -react
 *   after:2025-01-01T09:00 before:2026-12-31 dur:10m-45m views:5k-500k
 *   subs:<100k outlier:>2.5 vel:>150/h type:video link:github.com chapter:benchmark
 *   caption:"memory leak" regex:\b202[5-6]\b sort:outlier pages:5 4k:1 cc:1 gl:IN
 */
public class QueryDslParser {

    private static final Pattern TOKEN_PATTERN =
            Pattern.compile("([+-]?[a-zA-Z0-9_]+:\"(?:[^\"\\\\]|\\\\.)*\"|\"(?:[^\"\\\\]|\\\\.)*\"|\\S+)");

    private static final String[] DSL_PREFIXES = {
            "title:", "desc:", "description:", "channel:", "-channel:",
            "tag:", "-tag:", "link:", "-link:", "chapter:", "chapters:",
            "caption:", "transcript:", "regex:", "after:", "before:",
            "last:", "minage:", "tod:", "days:", "dur:", "duration:",
            "views:", "vel:", "subs:", "outlier:", "type:", "sort:",
            "cat:", "category:", "hl:", "gl:", "script:", "caps:", "emoji:",
            "pages:", "deep:", "watched:", "members:", "clickbait:",
            "4k:", "hd:", "hdr:", "cc:", "subs_cc:", "360:", "vr:", "3d:",
            "loc:", "all:", "any:", "exclude:"
    };

    /** Fast check used by the Xposed hook to detect if a YouTube query contains Ultra operators. */
    public static boolean containsUltraOperators(String raw) {
        if (raw == null || raw.isEmpty()) return false;
        String lower = raw.toLowerCase(Locale.ROOT);
        for (String p : DSL_PREFIXES) {
            if (lower.contains(p)) return true;
        }
        return false;
    }

    /** Parse inline DSL string on top of an existing FilterSpec (preserves UI selections not overridden). */
    public static FilterSpec parseInto(String raw, FilterSpec base) {
        FilterSpec f = base != null ? base.copy() : new FilterSpec();
        if (raw == null) return f;

        StringBuilder plainQuery = new StringBuilder();
        List<String> exactList = new ArrayList<>(FilterSpec.splitList(f.exactPhrases));
        List<String> exclList = new ArrayList<>(FilterSpec.splitTokens(f.excludeWords));
        List<String> titleList = new ArrayList<>(FilterSpec.splitList(f.titleMust));
        List<String> descList = new ArrayList<>(FilterSpec.splitList(f.descMust));
        List<String> chAllow = new ArrayList<>(FilterSpec.splitList(f.channelAllow));
        List<String> chBlock = new ArrayList<>(FilterSpec.splitList(f.channelBlock));
        List<String> hashMust = new ArrayList<>(FilterSpec.splitList(f.hashtagsMust));
        List<String> hashBlock = new ArrayList<>(FilterSpec.splitList(f.hashtagsBlock));
        List<String> tagMust = new ArrayList<>(FilterSpec.splitList(f.seoTagsMust));
        List<String> tagBlock = new ArrayList<>(FilterSpec.splitList(f.seoTagsBlock));
        List<String> linkMust = new ArrayList<>(FilterSpec.splitList(f.linksMust));
        List<String> linkBlock = new ArrayList<>(FilterSpec.splitList(f.linksBlock));
        List<String> chapList = new ArrayList<>(FilterSpec.splitList(f.chapterMust));
        List<String> capList = new ArrayList<>(FilterSpec.splitList(f.captionMust));
        List<String> allList = new ArrayList<>(FilterSpec.splitList(f.allWords));
        List<String> anyList = new ArrayList<>(FilterSpec.splitList(f.anyWords));

        Matcher m = TOKEN_PATTERN.matcher(raw.trim());
        while (m.find()) {
            String tok = m.group(1);
            if (tok.equalsIgnoreCase("OR") || tok.equals("|")) continue;

            // Quoted exact phrase
            if (tok.startsWith("\"") && tok.endsWith("\"") && tok.length() >= 2) {
                String ph = unquote(tok);
                if (!ph.isEmpty()) {
                    addUnique(exactList, ph);
                    if (plainQuery.length() > 0) plainQuery.append(' ');
                    plainQuery.append(ph);
                }
                continue;
            }

            // Excluded hashtag -#tag
            if (tok.startsWith("-#") && tok.length() > 2) {
                addUnique(hashBlock, tok.substring(2));
                continue;
            }
            // Required hashtag #tag
            if (tok.startsWith("#") && tok.length() > 1) {
                addUnique(hashMust, tok.substring(1));
                continue;
            }

            int colon = tok.indexOf(':');
            if (colon > 0 && colon < tok.length() - 1) {
                String key = tok.substring(0, colon).toLowerCase(Locale.ROOT);
                String val = unquote(tok.substring(colon + 1));
                String vl = val.toLowerCase(Locale.ROOT);

                switch (key) {
                    case "all": addUnique(allList, val); continue;
                    case "any": addUnique(anyList, val); continue;
                    case "exclude": addUnique(exclList, val); continue;
                    case "title": addUnique(titleList, val); continue;
                    case "desc":
                    case "description": addUnique(descList, val); continue;
                    case "channel": addUnique(chAllow, val); continue;
                    case "-channel": addUnique(chBlock, val); continue;
                    case "tag": addUnique(tagMust, val); continue;
                    case "-tag": addUnique(tagBlock, val); continue;
                    case "link": addUnique(linkMust, val); continue;
                    case "-link": addUnique(linkBlock, val); continue;
                    case "chapter":
                    case "chapters": addUnique(chapList, val); continue;
                    case "caption":
                    case "transcript": addUnique(capList, val); continue;
                    case "regex": f.regexPattern = val; continue;
                    case "after":
                    case "since": {
                        long ms = parseDateTime(val, false);
                        if (ms > 0) f.afterEpochMs = ms;
                        continue;
                    }
                    case "before": {
                        long ms = parseDateTime(val, true);
                        if (ms > 0) f.beforeEpochMs = ms;
                        continue;
                    }
                    case "last":
                    case "past":
                    case "within": {
                        int min = parseAgeMinutes(val);
                        if (min > 0) f.lastMinutes = min;
                        continue;
                    }
                    case "minage": {
                        int min = parseAgeMinutes(val);
                        if (min > 0) f.minAgeMinutes = min;
                        continue;
                    }
                    case "tod": {
                        String[] parts = val.split("-");
                        if (parts.length == 2) {
                            f.todStartMin = parseTimeOfDayMinutes(parts[0]);
                            f.todEndMin = parseTimeOfDayMinutes(parts[1]);
                        }
                        continue;
                    }
                    case "days": {
                        if (vl.startsWith("weeke")) f.daysFilter = FilterSpec.DAYS_WEEKEND;
                        else if (vl.startsWith("weekd")) f.daysFilter = FilterSpec.DAYS_WEEKDAY;
                        else f.daysFilter = FilterSpec.DAYS_ALL;
                        continue;
                    }
                    case "dur":
                    case "duration": {
                        long[] r = parseRange(val, true);
                        if (r[0] >= 0) f.minDurationSec = (int) r[0];
                        if (r[1] >= 0) f.maxDurationSec = (int) r[1];
                        continue;
                    }
                    case "views": {
                        long[] r = parseRange(val, false);
                        if (r[0] >= 0) f.minViews = r[0];
                        if (r[1] >= 0) f.maxViews = r[1];
                        continue;
                    }
                    case "vel": {
                        String cleaned = vl.replace("/h", "").replace("/hr", "").replace(">", "").replace("+", "");
                        double v = parseNumberDouble(cleaned);
                        if (v >= 0) f.minViewsPerHour = v;
                        continue;
                    }
                    case "subs": {
                        long[] r = parseRange(val, false);
                        if (r[0] >= 0) f.minSubs = r[0];
                        if (r[1] >= 0) f.maxSubs = r[1];
                        continue;
                    }
                    case "outlier": {
                        String cleaned = vl.replace("x", "").replace(">", "").replace("+", "");
                        double v = parseNumberDouble(cleaned);
                        if (v >= 0) f.minOutlier = v;
                        continue;
                    }
                    case "type": {
                        if (vl.startsWith("vid")) f.contentType = FilterSpec.TYPE_VIDEO;
                        else if (vl.startsWith("short")) f.contentType = FilterSpec.TYPE_SHORT;
                        else if (vl.startsWith("live")) f.contentType = FilterSpec.TYPE_LIVE;
                        else if (vl.startsWith("upcom") || vl.startsWith("prem")) f.contentType = FilterSpec.TYPE_UPCOMING;
                        else if (vl.startsWith("nolive")) f.contentType = FilterSpec.TYPE_NO_LIVE;
                        else if (vl.startsWith("play")) f.contentType = FilterSpec.TYPE_PLAYLIST;
                        else if (vl.startsWith("chan")) f.contentType = FilterSpec.TYPE_CHANNEL;
                        else f.contentType = FilterSpec.TYPE_ALL;
                        continue;
                    }
                    case "sort": {
                        if (vl.startsWith("new") || vl.startsWith("date")) f.sortBy = FilterSpec.SORT_NEWEST;
                        else if (vl.startsWith("old")) f.sortBy = FilterSpec.SORT_OLDEST;
                        else if (vl.startsWith("view") || vl.startsWith("most")) f.sortBy = FilterSpec.SORT_VIEWS_DESC;
                        else if (vl.startsWith("least")) f.sortBy = FilterSpec.SORT_VIEWS_ASC;
                        else if (vl.startsWith("short")) f.sortBy = FilterSpec.SORT_DURATION_ASC;
                        else if (vl.startsWith("long")) f.sortBy = FilterSpec.SORT_DURATION_DESC;
                        else if (vl.startsWith("vel")) f.sortBy = FilterSpec.SORT_VELOCITY;
                        else if (vl.startsWith("out")) f.sortBy = FilterSpec.SORT_OUTLIER;
                        else if (vl.startsWith("score")) f.sortBy = FilterSpec.SORT_SCORE;
                        else f.sortBy = FilterSpec.SORT_RELEVANCE;
                        continue;
                    }
                    case "cat":
                    case "category": f.categoryFilter = val; continue;
                    case "hl": f.langHl = val; continue;
                    case "gl": f.regionGl = val.toUpperCase(Locale.ROOT); continue;
                    case "script": f.scriptFilter = vl; continue;
                    case "caps": {
                        int n = (int) parseNumberDouble(vl.replace("<", "").replace("%", ""));
                        if (n >= 0 && n <= 100) f.maxCapsPercent = n;
                        continue;
                    }
                    case "emoji": {
                        int n = (int) parseNumberDouble(vl.replace("<", ""));
                        if (n >= 0) f.maxEmojis = n;
                        continue;
                    }
                    case "pages": {
                        int n = (int) parseNumberDouble(vl);
                        if (n >= 1) f.maxPages = Math.min(10, n);
                        continue;
                    }
                    case "deep": f.deepScan = isTruthy(vl); continue;
                    case "watched": f.hideWatched = !isTruthy(vl); continue;
                    case "members": f.hideMembersOnly = !isTruthy(vl); continue;
                    case "clickbait": f.hideClickbait = !isTruthy(vl); continue;
                    case "4k": f.feat4K = isTruthy(vl); continue;
                    case "hd": f.featHD = isTruthy(vl); continue;
                    case "hdr": f.featHDR = isTruthy(vl); continue;
                    case "cc": f.featCreativeCommons = isTruthy(vl); continue;
                    case "subs_cc": f.featCC = isTruthy(vl); continue;
                    case "360": f.feat360 = isTruthy(vl); continue;
                    case "vr": f.featVR180 = isTruthy(vl); continue;
                    case "3d": f.feat3D = isTruthy(vl); continue;
                    case "loc": f.featLocation = isTruthy(vl); continue;
                }
            }

            // Exclude plain word -foo
            if (tok.startsWith("-") && tok.length() > 1) {
                addUnique(exclList, tok.substring(1));
                continue;
            }

            if (plainQuery.length() > 0) plainQuery.append(' ');
            plainQuery.append(tok);
        }

        f.query = plainQuery.toString().trim();
        f.allWords = joinComma(allList);
        f.anyWords = joinComma(anyList);
        f.exactPhrases = joinComma(exactList);
        f.excludeWords = joinSpace(exclList);
        f.titleMust = joinComma(titleList);
        f.descMust = joinComma(descList);
        f.channelAllow = joinComma(chAllow);
        f.channelBlock = joinComma(chBlock);
        f.hashtagsMust = joinComma(hashMust);
        f.hashtagsBlock = joinComma(hashBlock);
        f.seoTagsMust = joinComma(tagMust);
        f.seoTagsBlock = joinComma(tagBlock);
        f.linksMust = joinComma(linkMust);
        f.linksBlock = joinComma(linkBlock);
        f.chapterMust = joinComma(chapList);
        f.captionMust = joinComma(capList);
        return f;
    }

    /** Export current FilterSpec as a copyable Google-style DSL query line. */
    public static String toDsl(FilterSpec f) {
        StringBuilder sb = new StringBuilder();
        if (!f.query.trim().isEmpty()) sb.append(f.query.trim());
        appendQuotedList(sb, "", f.exactPhrases);
        appendPrefixedList(sb, "title:", f.titleMust);
        appendPrefixedList(sb, "desc:", f.descMust);
        appendPrefixedList(sb, "channel:", f.channelAllow);
        appendPrefixedList(sb, "-channel:", f.channelBlock);
        for (String h : FilterSpec.splitList(f.hashtagsMust)) {
            append(sb, "#" + (h.startsWith("#") ? h.substring(1) : h));
        }
        for (String h : FilterSpec.splitList(f.hashtagsBlock)) {
            append(sb, "-#" + (h.startsWith("#") ? h.substring(1) : h));
        }
        appendPrefixedList(sb, "tag:", f.seoTagsMust);
        appendPrefixedList(sb, "-tag:", f.seoTagsBlock);
        appendPrefixedList(sb, "link:", f.linksMust);
        appendPrefixedList(sb, "-link:", f.linksBlock);
        appendPrefixedList(sb, "chapter:", f.chapterMust);
        appendPrefixedList(sb, "caption:", f.captionMust);
        if (!f.regexPattern.trim().isEmpty()) append(sb, "regex:\"" + f.regexPattern.trim() + "\"");
        for (String e : FilterSpec.splitTokens(f.excludeWords)) append(sb, "-" + e);
        if (f.lastMinutes > 0) append(sb, "last:" + formatAgeMinutes(f.lastMinutes));
        if (f.minAgeMinutes > 0) append(sb, "minage:" + formatAgeMinutes(f.minAgeMinutes));
        if (f.afterEpochMs > 0) append(sb, "after:" + formatIsoShort(f.afterEpochMs));
        if (f.beforeEpochMs > 0) append(sb, "before:" + formatIsoShort(f.beforeEpochMs));
        if (f.todStartMin >= 0 && f.todEndMin >= 0) {
            append(sb, String.format(Locale.US, "tod:%02d:%02d-%02d:%02d",
                    f.todStartMin / 60, f.todStartMin % 60, f.todEndMin / 60, f.todEndMin % 60));
        }
        if (!FilterSpec.DAYS_ALL.equals(f.daysFilter)) append(sb, "days:" + f.daysFilter);
        if (!FilterSpec.TYPE_ALL.equals(f.contentType)) append(sb, "type:" + f.contentType);
        if (f.minDurationSec >= 0 || f.maxDurationSec >= 0) {
            if (f.minDurationSec >= 0 && f.maxDurationSec >= 0)
                append(sb, "dur:" + formatDurShort(f.minDurationSec) + "-" + formatDurShort(f.maxDurationSec));
            else if (f.minDurationSec >= 0)
                append(sb, "dur:>" + formatDurShort(f.minDurationSec));
            else
                append(sb, "dur:<" + formatDurShort(f.maxDurationSec));
        }
        if (f.minViews >= 0 || f.maxViews >= 0) {
            if (f.minViews >= 0 && f.maxViews >= 0)
                append(sb, "views:" + VideoItem.formatCount(f.minViews) + "-" + VideoItem.formatCount(f.maxViews));
            else if (f.minViews >= 0) append(sb, "views:>" + VideoItem.formatCount(f.minViews));
            else append(sb, "views:<" + VideoItem.formatCount(f.maxViews));
        }
        if (f.minViewsPerHour >= 0) append(sb, "vel:>" + (long) f.minViewsPerHour + "/h");
        if (f.minSubs >= 0 || f.maxSubs >= 0) {
            if (f.minSubs >= 0 && f.maxSubs >= 0)
                append(sb, "subs:" + VideoItem.formatCount(f.minSubs) + "-" + VideoItem.formatCount(f.maxSubs));
            else if (f.minSubs >= 0) append(sb, "subs:>" + VideoItem.formatCount(f.minSubs));
            else append(sb, "subs:<" + VideoItem.formatCount(f.maxSubs));
        }
        if (f.minOutlier >= 0) append(sb, String.format(Locale.US, "outlier:>%.1f", f.minOutlier));
        if (f.feat4K) append(sb, "4k:1");
        if (f.featHD) append(sb, "hd:1");
        if (f.featHDR) append(sb, "hdr:1");
        if (f.featCreativeCommons) append(sb, "cc:1");
        if (f.featCC) append(sb, "subs_cc:1");
        if (f.feat360) append(sb, "360:1");
        if (f.featVR180) append(sb, "vr:1");
        if (f.feat3D) append(sb, "3d:1");
        if (!f.categoryFilter.trim().isEmpty()) append(sb, "cat:\"" + f.categoryFilter.trim() + "\"");
        if (!f.regionGl.trim().isEmpty()) append(sb, "gl:" + f.regionGl.trim());
        if (!f.langHl.trim().isEmpty()) append(sb, "hl:" + f.langHl.trim());
        if (!FilterSpec.SCRIPT_ANY.equals(f.scriptFilter)) append(sb, "script:" + f.scriptFilter);
        if (f.maxCapsPercent < 100) append(sb, "caps:<" + f.maxCapsPercent);
        if (f.maxEmojis >= 0) append(sb, "emoji:<" + f.maxEmojis);
        if (f.hideClickbait) append(sb, "clickbait:0");
        if (f.hideWatched) append(sb, "watched:0");
        if (f.hideMembersOnly) append(sb, "members:0");
        if (!FilterSpec.SORT_RELEVANCE.equals(f.sortBy)) append(sb, "sort:" + f.sortBy);
        if (f.maxPages != 3) append(sb, "pages:" + f.maxPages);
        if (f.deepScan) append(sb, "deep:1");
        return sb.toString().trim();
    }

    // ---- Helpers ----

    public static long parseDurationSeconds(String s) {
        if (s == null) return -1;
        String t = s.trim().toLowerCase(Locale.ROOT);
        if (t.isEmpty()) return -1;
        if (t.contains(":")) {
            String[] parts = t.split(":");
            long sec = 0;
            for (String p : parts) {
                try { sec = sec * 60 + Long.parseLong(p.trim()); } catch (Exception e) { return -1; }
            }
            return sec;
        }
        Matcher m = Pattern.compile("(?:(\\d+(?:\\.\\d+)?)h)?\\s*(?:(\\d+(?:\\.\\d+)?)m)?\\s*(?:(\\d+(?:\\.\\d+)?)s)?").matcher(t);
        if (m.matches() && (m.group(1) != null || m.group(2) != null || m.group(3) != null)) {
            double total = 0;
            if (m.group(1) != null) total += Double.parseDouble(m.group(1)) * 3600;
            if (m.group(2) != null) total += Double.parseDouble(m.group(2)) * 60;
            if (m.group(3) != null) total += Double.parseDouble(m.group(3));
            return (long) total;
        }
        double n = parseNumberDouble(t);
        return n >= 0 ? (long) n : -1;
    }

    public static int parseAgeMinutes(String s) {
        if (s == null) return 0;
        String t = s.trim().toLowerCase(Locale.ROOT)
                .replace("past", "")
                .replace("last", "")
                .replace("within", "")
                .replace(",", "")
                .trim();
        if (t.isEmpty()) return 0;
        // Support shorthand like 1k, 2k, 4k minutes (if user previously typed raw minutes)
        if (t.matches("^\\d+(?:\\.\\d+)?k$")) {
            return (int) Math.round(Double.parseDouble(t.substring(0, t.length() - 1)) * 1000.0);
        }
        Matcher m = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*(months?|mos?|weeks?|wks?|days?|hours?|hrs?|minutes?|mins?|years?|yrs?|mo|w|d|h|m|y)?").matcher(t);
        if (!m.find()) return 0;
        double n = Double.parseDouble(m.group(1));
        if (n <= 0) return 0;
        String unit = m.group(2);
        // Bare number with no unit = minutes (preserves backward compatibility with "1440", "60", "360")
        if (unit == null || unit.isEmpty()) return (int) Math.round(n);
        if (unit.startsWith("mo")) return (int) Math.round(n * 43200.0);
        if (unit.startsWith("min") || unit.equals("m")) return (int) Math.round(n);
        if (unit.startsWith("h")) return (int) Math.round(n * 60.0);
        if (unit.startsWith("d")) return (int) Math.round(n * 1440.0);
        if (unit.startsWith("w")) return (int) Math.round(n * 10080.0);
        if (unit.startsWith("y")) return (int) Math.round(n * 525600.0);
        return (int) Math.round(n);
    }

    public static long parseHumanCount(String s) {
        if (s == null) return -1;
        String t = s.trim().toUpperCase(Locale.ROOT).replace(",", "").replace("+", "");
        if (t.isEmpty()) return -1;
        double mult = 1.0;
        if (t.endsWith("B")) { mult = 1_000_000_000.0; t = t.substring(0, t.length() - 1); }
        else if (t.endsWith("M")) { mult = 1_000_000.0; t = t.substring(0, t.length() - 1); }
        else if (t.endsWith("K")) { mult = 1_000.0; t = t.substring(0, t.length() - 1); }
        try { return (long) Math.round(Double.parseDouble(t.trim()) * mult); }
        catch (Exception e) { return -1; }
    }

    private static long[] parseRange(String val, boolean isDuration) {
        long min = -1, max = -1;
        String t = val.trim();
        if (t.startsWith(">=") || t.startsWith(">")) {
            String x = t.replaceAll("^>=?", "");
            min = isDuration ? parseDurationSeconds(x) : parseHumanCount(x);
        } else if (t.startsWith("<=") || t.startsWith("<")) {
            String x = t.replaceAll("^<=?", "");
            max = isDuration ? parseDurationSeconds(x) : parseHumanCount(x);
        } else if (t.contains("-") || t.contains("..")) {
            String[] p = t.split("\\.\\.|(?<=\\w)-");
            if (p.length >= 2) {
                min = isDuration ? parseDurationSeconds(p[0]) : parseHumanCount(p[0]);
                max = isDuration ? parseDurationSeconds(p[1]) : parseHumanCount(p[1]);
            }
        } else {
            min = isDuration ? parseDurationSeconds(t) : parseHumanCount(t);
        }
        return new long[]{min, max};
    }

    public static long parseDateTime(String s, boolean endOfRange) {
        if (s == null || s.trim().isEmpty()) return -1;
        String t = s.trim().replace(' ', 'T');
        String[] patterns = {
                "yyyy-MM-dd'T'HH:mm:ss",
                "yyyy-MM-dd'T'HH:mm",
                "yyyy-MM-dd",
                "yyyy-MM",
                "yyyy"
        };
        for (String p : patterns) {
            try {
                SimpleDateFormat sdf = new SimpleDateFormat(p, Locale.US);
                sdf.setTimeZone(TimeZone.getDefault());
                Date d = sdf.parse(t);
                if (d != null) {
                    Calendar c = Calendar.getInstance();
                    c.setTime(d);
                    if (endOfRange) {
                        if (p.equals("yyyy-MM-dd")) {
                            c.set(Calendar.HOUR_OF_DAY, 23);
                            c.set(Calendar.MINUTE, 59);
                            c.set(Calendar.SECOND, 59);
                        } else if (p.equals("yyyy-MM")) {
                            c.set(Calendar.DAY_OF_MONTH, c.getActualMaximum(Calendar.DAY_OF_MONTH));
                            c.set(Calendar.HOUR_OF_DAY, 23);
                            c.set(Calendar.MINUTE, 59);
                        } else if (p.equals("yyyy")) {
                            c.set(Calendar.MONTH, Calendar.DECEMBER);
                            c.set(Calendar.DAY_OF_MONTH, 31);
                            c.set(Calendar.HOUR_OF_DAY, 23);
                            c.set(Calendar.MINUTE, 59);
                        }
                    }
                    return c.getTimeInMillis();
                }
            } catch (Exception ignored) {}
        }
        return -1;
    }

    private static int parseTimeOfDayMinutes(String s) {
        String[] p = s.trim().split(":");
        try {
            int h = Integer.parseInt(p[0]);
            int m = p.length > 1 ? Integer.parseInt(p[1]) : 0;
            if (h >= 0 && h <= 23 && m >= 0 && m <= 59) return h * 60 + m;
        } catch (Exception ignored) {}
        return -1;
    }

    private static double parseNumberDouble(String s) {
        try { return Double.parseDouble(s.trim().replace(",", "")); } catch (Exception e) { return -1; }
    }

    private static boolean isTruthy(String v) {
        return v.equals("1") || v.equals("true") || v.equals("yes") || v.equals("on");
    }

    private static String unquote(String s) {
        String t = s.trim();
        if (t.startsWith("\"") && t.endsWith("\"") && t.length() >= 2) {
            return t.substring(1, t.length() - 1).replace("\\\"", "\"");
        }
        return t;
    }

    public static String formatAgeMinutes(int min) {
        if (min % 525600 == 0) return (min / 525600) + "y";
        if (min % 43200 == 0) return (min / 43200) + "mo";
        if (min % 10080 == 0) return (min / 10080) + "w";
        if (min % 1440 == 0) return (min / 1440) + "d";
        if (min % 60 == 0) return (min / 60) + "h";
        return min + "m";
    }

    private static String formatDurShort(int sec) {
        if (sec % 3600 == 0 && sec >= 3600) return (sec / 3600) + "h";
        if (sec % 60 == 0 && sec >= 60) return (sec / 60) + "m";
        return sec + "s";
    }

    public static String formatIsoShort(long ms) {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US);
        String out = sdf.format(new Date(ms));
        return out.endsWith("T00:00") ? out.substring(0, 10) : out;
    }

    private static void addUnique(List<String> list, String v) {
        String c = v.trim();
        if (c.isEmpty()) return;
        for (String x : list) if (x.equalsIgnoreCase(c)) return;
        list.add(c);
    }

    private static String joinComma(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String x : list) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(x);
        }
        return sb.toString();
    }

    private static String joinSpace(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String x : list) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(x);
        }
        return sb.toString();
    }

    private static void append(StringBuilder sb, String s) {
        if (sb.length() > 0) sb.append(' ');
        sb.append(s);
    }

    private static void appendPrefixedList(StringBuilder sb, String prefix, String raw) {
        for (String s : FilterSpec.splitList(raw)) {
            append(sb, s.contains(" ") ? prefix + "\"" + s + "\"" : prefix + s);
        }
    }

    private static void appendQuotedList(StringBuilder sb, String prefix, String raw) {
        for (String s : FilterSpec.splitList(raw)) {
            append(sb, prefix + "\"" + s + "\"");
        }
    }
}
