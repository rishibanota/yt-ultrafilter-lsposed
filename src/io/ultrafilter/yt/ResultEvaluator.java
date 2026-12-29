package io.ultrafilter.yt;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic client-side evaluator, scorer, snippet highlighter, and multi-criterion sorter.
 */
public class ResultEvaluator {

    private static final Pattern RELATIVE_AGE =
            Pattern.compile("(\\d+)\\s*(second|sec|minute|min|hour|hr|day|week|wk|month|mo|year|yr)s?\\s+ago", Pattern.CASE_INSENSITIVE);
    private static final Pattern DATE_TEXT =
            Pattern.compile("(?:premiered|streamed live on|on)?\\s*([A-Z][a-z]{2,8}\\s+\\d{1,2},\\s+\\d{4})", Pattern.CASE_INSENSITIVE);
    private static final Pattern ISO_DATE =
            Pattern.compile("(\\d{4}-\\d{2}-\\d{2}(?:T\\d{2}:\\d{2}(?::\\d{2})?(?:[+-]\\d{2}:\\d{2}|Z)?)?)");

    private final FilterSpec f;
    private final Set<String> globalBlocked;
    private final Set<String> watchedIds;
    private final Pattern compiledRegex;
    private final List<String> allWords;
    private final List<String> anyWords;
    private final List<String> exactPhrases;
    private final List<String> excludeWords;
    private final List<String> titleMust;
    private final List<String> descMust;
    private final List<String> channelMust;
    private final List<String> channelAllow;
    private final List<String> channelBlock;
    private final List<String> hashtagsMust;
    private final List<String> hashtagsAny;
    private final List<String> hashtagsBlock;
    private final List<String> seoTagsMust;
    private final List<String> seoTagsBlock;
    private final List<String> linksMust;
    private final List<String> linksBlock;
    private final List<String> chapterMust;
    private final List<String> captionMust;
    private final List<String> clickbaitPhrases = FilterSpec.buildClickbaitPhrases();
    private final long nowMs = System.currentTimeMillis();

    public ResultEvaluator(FilterSpec spec, Set<String> globalBlocked, Set<String> watchedIds) {
        this.f = spec;
        this.globalBlocked = globalBlocked;
        this.watchedIds = watchedIds;

        Pattern rx = null;
        if (spec.regexPattern != null && !spec.regexPattern.trim().isEmpty()) {
            try {
                int flags = spec.caseSensitive ? 0 : Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
                rx = Pattern.compile(spec.regexPattern.trim(), flags);
            } catch (Exception ignored) {}
        }
        this.compiledRegex = rx;

        this.allWords = FilterSpec.splitTokens(spec.allWords);
        this.anyWords = FilterSpec.splitList(spec.anyWords);
        this.exactPhrases = FilterSpec.splitList(spec.exactPhrases);
        this.excludeWords = FilterSpec.splitTokens(spec.excludeWords);
        this.titleMust = FilterSpec.splitList(spec.titleMust);
        this.descMust = FilterSpec.splitList(spec.descMust);
        this.channelMust = FilterSpec.splitList(spec.channelMust);
        this.channelAllow = FilterSpec.splitList(spec.channelAllow);
        this.channelBlock = FilterSpec.splitList(spec.channelBlock);
        this.hashtagsMust = FilterSpec.splitList(spec.hashtagsMust);
        this.hashtagsAny = FilterSpec.splitList(spec.hashtagsAny);
        this.hashtagsBlock = FilterSpec.splitList(spec.hashtagsBlock);
        this.seoTagsMust = FilterSpec.splitList(spec.seoTagsMust);
        this.seoTagsBlock = FilterSpec.splitList(spec.seoTagsBlock);
        this.linksMust = FilterSpec.splitList(spec.linksMust);
        this.linksBlock = FilterSpec.splitList(spec.linksBlock);
        this.chapterMust = FilterSpec.splitList(spec.chapterMust);
        this.captionMust = FilterSpec.splitList(spec.captionMust);
    }

    /** Compute derived metrics on the item even before filtering (used for badges/sorting). */
    public void computeMetrics(VideoItem v) {
        v.allCapsPercent = calcCapsPercent(v.title);
        v.emojiCount = calcEmojiCount(v.title);
        v.detectedScript = detectScript(v.title);

        if (v.publishEpochMs <= 0) {
            if (v.publishDateIso != null && !v.publishDateIso.isEmpty()) {
                long exact = parseIsoDate(v.publishDateIso);
                if (exact > 0) {
                    v.publishEpochMs = exact;
                    v.exactTimestamp = true;
                }
            }
            if (v.publishEpochMs <= 0 && v.publishedText != null && !v.publishedText.isEmpty()) {
                v.publishEpochMs = parseRelativePublished(v.publishedText, nowMs);
            }
        }

        if (v.viewCount >= 0 && v.publishEpochMs > 0) {
            double ageHours = Math.max(0.25, (nowMs - v.publishEpochMs) / 3_600_000.0);
            v.viewsPerHour = v.viewCount / ageHours;
        }
        if (v.viewCount >= 0 && v.subscriberCount > 0) {
            v.outlierScore = (double) v.viewCount / (double) v.subscriberCount;
        }
        if (v.videoWidth > 0 && v.videoHeight > 0) {
            v.isVertical = v.videoHeight > v.videoWidth;
        } else if (v.thumbWidth > 0 && v.thumbHeight > 0) {
            v.isVertical = v.thumbHeight > v.thumbWidth;
        }
        if ("short".equals(v.kind) || (v.url != null && v.url.contains("/shorts/"))) {
            v.isShortsHeuristic = true;
        } else if ("video".equals(v.kind) && f.strictShortsCheck
                && v.durationSec > 0 && v.durationSec <= 180
                && (v.isVertical || v.title.toLowerCase(Locale.ROOT).contains("#shorts")
                    || v.getBestDescription().toLowerCase(Locale.ROOT).contains("#shorts"))) {
            v.isShortsHeuristic = true;
        }
    }

    /** Returns true if the VideoItem passes EVERY enabled filter constraint. */
    public boolean matches(VideoItem v) {
        computeMetrics(v);
        v.matchReasons.clear();
        v.highlightSnippet = "";
        v.jumpToSec = -1;
        double score = 10.0;

        // Dedupe/noise checks
        if (f.hideMixes && v.isMix) return false;
        if (f.hideMembersOnly && v.isMembersOnly) return false;
        if (f.hideWatched && watchedIds != null && watchedIds.contains(v.id)) return false;

        // Global blocked channels
        String chNameLow = safeLow(v.channelName);
        String chIdLow = safeLow(v.channelId);
        String chHandleLow = safeLow(v.channelHandle);
        if (globalBlocked != null && !globalBlocked.isEmpty()) {
            if (globalBlocked.contains(chNameLow) || globalBlocked.contains(chIdLow)
                    || (!chHandleLow.isEmpty() && globalBlocked.contains(chHandleLow))) {
                return false;
            }
        }

        // Strict content type mode
        if (!matchesType(v)) return false;

        // Channel allow / block / must
        if (!channelAllow.isEmpty()) {
            boolean ok = false;
            for (String allow : channelAllow) {
                String a = allow.toLowerCase(Locale.ROOT).replaceFirst("^@", "");
                if (chNameLow.contains(a) || chIdLow.equals(a) || chHandleLow.replaceFirst("^@", "").contains(a)) {
                    ok = true;
                    break;
                }
            }
            if (!ok) return false;
            v.matchReasons.add("CHANNEL");
            score += 15;
        }
        for (String blk : channelBlock) {
            String b = blk.toLowerCase(Locale.ROOT).replaceFirst("^@", "");
            if (chNameLow.contains(b) || chIdLow.equals(b) || chHandleLow.replaceFirst("^@", "").contains(b)) {
                return false;
            }
        }
        for (String cm : channelMust) {
            if (!matchText(v.channelName + " " + v.channelHandle, cm)) return false;
            score += 8;
        }

        // Duration range (for videos/shorts/lives with known duration)
        if ((f.minDurationSec >= 0 || f.maxDurationSec >= 0) && ("video".equals(v.kind) || "short".equals(v.kind))) {
            if (v.durationSec < 0) return false;
            if (f.minDurationSec >= 0 && v.durationSec < f.minDurationSec) return false;
            if (f.maxDurationSec >= 0 && v.durationSec > f.maxDurationSec) return false;
            score += 5;
        }

        // Quality / Feature flags
        if (f.feat4K && !v.has4K) return false;
        if (f.featHD && !(v.hasHD || v.has4K)) return false;
        if (f.featHDR && !v.hasHDR) return false;
        if (f.featCC && !v.hasCC) return false;
        if (f.featCreativeCommons && !v.isCreativeCommons) return false;
        if (f.feat360 && !v.is360) return false;

        // Category filter
        if (!f.categoryFilter.trim().isEmpty()) {
            if (v.deepScanned && !safeLow(v.category).contains(f.categoryFilter.trim().toLowerCase(Locale.ROOT))) {
                return false;
            } else if (!v.deepScanned && !v.category.isEmpty()
                    && !safeLow(v.category).contains(f.categoryFilter.trim().toLowerCase(Locale.ROOT))) {
                return false;
            }
            if (!v.category.isEmpty()) {
                v.matchReasons.add(v.category.toUpperCase(Locale.ROOT));
                score += 6;
            }
        }

        // Date / Time / Interval checks
        if (!matchesDateAndTime(v)) return false;

        // Numeric audience filters
        if (f.minViews >= 0 && (v.viewCount < 0 || v.viewCount < f.minViews)) return false;
        if (f.maxViews >= 0 && (v.viewCount < 0 || v.viewCount > f.maxViews)) return false;
        if (f.minViewsPerHour >= 0 && (v.viewsPerHour < 0 || v.viewsPerHour < f.minViewsPerHour)) return false;
        if (f.minSubs >= 0 && (v.subscriberCount < 0 || v.subscriberCount < f.minSubs)) return false;
        if (f.maxSubs >= 0 && (v.subscriberCount < 0 || v.subscriberCount > f.maxSubs)) return false;
        if (f.minOutlier >= 0 && (v.outlierScore < 0 || v.outlierScore < f.minOutlier)) return false;
        if (v.outlierScore >= 2.0) score += Math.min(25, v.outlierScore * 3.0);

        // Script filter
        if (!FilterSpec.SCRIPT_ANY.equals(f.scriptFilter)) {
            if (FilterSpec.SCRIPT_NO_CJK.equals(f.scriptFilter)) {
                if ("cjk".equals(v.detectedScript)) return false;
            } else if (!f.scriptFilter.equals(v.detectedScript)) {
                return false;
            }
        }

        // Anti-clickbait shield
        if (f.maxCapsPercent < 100 && v.allCapsPercent > f.maxCapsPercent) return false;
        if (f.maxEmojis >= 0 && v.emojiCount > f.maxEmojis) return false;
        if (f.hideClickbait) {
            String tl = safeLow(v.title);
            for (String cb : clickbaitPhrases) {
                if (tl.contains(cb)) return false;
            }
        }

        // Build searchable blobs
        String titleText = v.title != null ? v.title : "";
        String descText = v.getBestDescription();
        String chText = (v.channelName != null ? v.channelName : "") + " " + (v.channelHandle != null ? v.channelHandle : "");
        String tagsText = joinList(v.seoTags);
        String hashText = joinList(v.hashtags);
        String allText = titleText + "\n" + descText + "\n" + chText + "\n" + tagsText + "\n" + hashText;

        String scopeText = allText;
        if (FilterSpec.SCOPE_TITLE.equals(f.keywordScope)) scopeText = titleText;
        else if (FilterSpec.SCOPE_DESC.equals(f.keywordScope)) scopeText = descText;
        else if (FilterSpec.SCOPE_CHANNEL.equals(f.keywordScope)) scopeText = chText;

        // Exclude words (checked across all fields!)
        for (String ex : excludeWords) {
            if (matchText(allText, ex)) return false;
        }

        // Compulsory words (allWords)
        for (String w : allWords) {
            if (!matchText(scopeText, w)) return false;
            score += matchText(titleText, w) ? 14 : 6;
        }

        // Exact phrases
        for (String ph : exactPhrases) {
            if (!matchText(scopeText, ph)) return false;
            v.matchReasons.add("EXACT");
            score += matchText(titleText, ph) ? 22 : 12;
            if (v.highlightSnippet.isEmpty()) v.highlightSnippet = extractSnippet(descText, ph);
        }

        // Any words (OR)
        if (!anyWords.isEmpty()) {
            boolean found = false;
            for (String w : anyWords) {
                if (matchText(scopeText, w)) {
                    found = true;
                    score += 8;
                    if (v.highlightSnippet.isEmpty()) v.highlightSnippet = extractSnippet(descText, w);
                }
            }
            if (!found) return false;
        }

        // Regex pattern
        if (compiledRegex != null) {
            Matcher rm = compiledRegex.matcher(scopeText);
            if (!rm.find()) return false;
            v.matchReasons.add("REGEX");
            score += 18;
            if (v.highlightSnippet.isEmpty()) v.highlightSnippet = extractSnippet(scopeText, rm.group());
        }

        // Title compulsory
        for (String tw : titleMust) {
            if (!matchText(titleText, tw)) return false;
            v.matchReasons.add("TITLE");
            score += 16;
        }

        // Full description compulsory
        for (String dw : descMust) {
            if (!matchText(descText, dw)) return false;
            v.matchReasons.add("DESC");
            score += 14;
            if (v.highlightSnippet.isEmpty()) v.highlightSnippet = extractSnippet(descText, dw);
        }

        // Hashtags (#must / #any / -#block)
        for (String hb : hashtagsBlock) {
            String clean = normalizeHash(hb);
            if (containsHash(v, clean)) return false;
        }
        for (String hm : hashtagsMust) {
            String clean = normalizeHash(hm);
            if (!containsHash(v, clean)) return false;
            v.matchReasons.add(clean);
            score += 12;
        }
        if (!hashtagsAny.isEmpty()) {
            boolean ok = false;
            for (String ha : hashtagsAny) {
                String clean = normalizeHash(ha);
                if (containsHash(v, clean)) {
                    ok = true;
                    v.matchReasons.add(clean);
                    score += 10;
                }
            }
            if (!ok) return false;
        }

        // Hidden SEO tags (videoDetails.keywords)
        for (String tb : seoTagsBlock) {
            if (matchText(tagsText, tb)) return false;
        }
        for (String tm : seoTagsMust) {
            if (!matchText(tagsText, tm)) return false;
            v.matchReasons.add("SEO-TAG");
            score += 15;
        }

        // External links in description
        String linksJoined = joinList(v.externalLinks) + "\n" + descText;
        for (String lb : linksBlock) {
            if (safeLow(linksJoined).contains(lb.toLowerCase(Locale.ROOT))) return false;
        }
        for (String lm : linksMust) {
            if (!safeLow(linksJoined).contains(lm.toLowerCase(Locale.ROOT))) return false;
            v.matchReasons.add("LINK:" + lm);
            score += 16;
        }

        // Chapters search (sets jumpToSec to matched chapter!)
        for (String chQ : chapterMust) {
            VideoItem.Chapter hit = null;
            for (VideoItem.Chapter ch : v.chapters) {
                if (matchText(ch.title, chQ)) {
                    hit = ch;
                    break;
                }
            }
            if (hit == null) return false;
            v.matchReasons.add("CH " + VideoItem.formatDuration(hit.seconds));
            if (v.jumpToSec < 0) v.jumpToSec = hit.seconds;
            if (v.highlightSnippet.isEmpty()) v.highlightSnippet = "Chapter " + VideoItem.formatDuration(hit.seconds) + ": " + hit.title;
            score += 20;
        }

        // Caption / Spoken transcript search (sets jumpToSec!)
        for (String capQ : captionMust) {
            VideoItem.CaptionHit hit = null;
            for (VideoItem.CaptionHit ch : v.captionHits) {
                if (matchText(ch.text, capQ)) {
                    hit = ch;
                    break;
                }
            }
            if (hit == null) return false;
            v.matchReasons.add("SAID " + VideoItem.formatDuration(hit.seconds));
            if (v.jumpToSec < 0) v.jumpToSec = hit.seconds;
            v.highlightSnippet = "“" + hit.text + "” @ " + VideoItem.formatDuration(hit.seconds);
            score += 25;
        }

        // Base query bonus scoring
        for (String qw : FilterSpec.splitTokens(f.query)) {
            if (matchText(titleText, qw)) score += 8;
            else if (matchText(descText, qw)) score += 3;
        }
        if (v.exactTimestamp) score += 2;
        v.matchScore = score;
        return true;
    }

    private boolean matchesType(VideoItem v) {
        switch (f.contentType) {
            case FilterSpec.TYPE_ALL: return true;
            case FilterSpec.TYPE_VIDEO:
                if (!"video".equals(v.kind)) return false;
                if (f.strictShortsCheck && v.isShortsHeuristic) return false;
                return true;
            case FilterSpec.TYPE_SHORT:
                return "short".equals(v.kind) || v.isShortsHeuristic;
            case FilterSpec.TYPE_LIVE:
                return v.isLive || "live".equals(v.kind);
            case FilterSpec.TYPE_UPCOMING:
                return v.isUpcoming || "upcoming".equals(v.kind);
            case FilterSpec.TYPE_NO_LIVE:
                return !v.isLive && !v.isUpcoming && !"live".equals(v.kind) && !"upcoming".equals(v.kind);
            case FilterSpec.TYPE_PLAYLIST:
                return "playlist".equals(v.kind);
            case FilterSpec.TYPE_CHANNEL:
                return "channel".equals(v.kind);
            default:
                return true;
        }
    }

    private boolean matchesDateAndTime(VideoItem v) {
        boolean needDate = f.afterEpochMs > 0 || f.beforeEpochMs > 0
                || f.lastMinutes > 0 || f.minAgeMinutes > 0
                || f.todStartMin >= 0 || f.todEndMin >= 0
                || !FilterSpec.DAYS_ALL.equals(f.daysFilter);
        if (!needDate) return true;
        if (v.publishEpochMs <= 0) return false;

        if (f.afterEpochMs > 0 && v.publishEpochMs < f.afterEpochMs) return false;
        if (f.beforeEpochMs > 0 && v.publishEpochMs > f.beforeEpochMs) return false;
        if (f.lastMinutes > 0) {
            long minEpoch = nowMs - f.lastMinutes * 60_000L;
            // Smart boundary grace for YouTube's rounded relative date strings (e.g. "1 month ago", "4 weeks ago", "7 days ago")
            if (!v.exactTimestamp) {
                if (f.lastMinutes >= 28 * 1440) minEpoch -= 3L * 86_400_000L;
                else if (f.lastMinutes >= 7 * 1440) minEpoch -= 18L * 3_600_000L;
                else if (f.lastMinutes >= 1440) minEpoch -= 2L * 3_600_000L;
            }
            if (v.publishEpochMs < minEpoch) return false;
        }
        if (f.minAgeMinutes > 0) {
            long maxEpoch = nowMs - f.minAgeMinutes * 60_000L;
            if (v.publishEpochMs > maxEpoch) return false;
        }
        if (f.todStartMin >= 0 && f.todEndMin >= 0) {
            Calendar cal = Calendar.getInstance();
            cal.setTimeInMillis(v.publishEpochMs);
            int minOfDay = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);
            if (f.todStartMin <= f.todEndMin) {
                if (minOfDay < f.todStartMin || minOfDay > f.todEndMin) return false;
            } else {
                // Overnight window e.g. 22:00 - 06:00
                if (minOfDay < f.todStartMin && minOfDay > f.todEndMin) return false;
            }
        }
        if (!FilterSpec.DAYS_ALL.equals(f.daysFilter)) {
            Calendar cal = Calendar.getInstance();
            cal.setTimeInMillis(v.publishEpochMs);
            int dow = cal.get(Calendar.DAY_OF_WEEK);
            boolean isWeekend = (dow == Calendar.SATURDAY || dow == Calendar.SUNDAY);
            if (FilterSpec.DAYS_WEEKEND.equals(f.daysFilter) && !isWeekend) return false;
            if (FilterSpec.DAYS_WEEKDAY.equals(f.daysFilter) && isWeekend) return false;
        }
        return true;
    }

    public void sortResults(List<VideoItem> items) {
        switch (f.sortBy) {
            case FilterSpec.SORT_NEWEST:
                Collections.sort(items, (a, b) -> Long.compare(b.publishEpochMs, a.publishEpochMs));
                break;
            case FilterSpec.SORT_OLDEST:
                Collections.sort(items, (a, b) -> {
                    long am = a.publishEpochMs > 0 ? a.publishEpochMs : Long.MAX_VALUE;
                    long bm = b.publishEpochMs > 0 ? b.publishEpochMs : Long.MAX_VALUE;
                    return Long.compare(am, bm);
                });
                break;
            case FilterSpec.SORT_VIEWS_DESC:
                Collections.sort(items, (a, b) -> Long.compare(b.viewCount, a.viewCount));
                break;
            case FilterSpec.SORT_VIEWS_ASC:
                Collections.sort(items, (a, b) -> {
                    long av = a.viewCount >= 0 ? a.viewCount : Long.MAX_VALUE;
                    long bv = b.viewCount >= 0 ? b.viewCount : Long.MAX_VALUE;
                    return Long.compare(av, bv);
                });
                break;
            case FilterSpec.SORT_DURATION_ASC:
                Collections.sort(items, (a, b) -> {
                    long ad = a.durationSec >= 0 ? a.durationSec : Long.MAX_VALUE;
                    long bd = b.durationSec >= 0 ? b.durationSec : Long.MAX_VALUE;
                    return Long.compare(ad, bd);
                });
                break;
            case FilterSpec.SORT_DURATION_DESC:
                Collections.sort(items, (a, b) -> Long.compare(b.durationSec, a.durationSec));
                break;
            case FilterSpec.SORT_VELOCITY:
                Collections.sort(items, (a, b) -> Double.compare(b.viewsPerHour, a.viewsPerHour));
                break;
            case FilterSpec.SORT_OUTLIER:
                Collections.sort(items, (a, b) -> Double.compare(b.outlierScore, a.outlierScore));
                break;
            case FilterSpec.SORT_SCORE:
                Collections.sort(items, (a, b) -> Double.compare(b.matchScore, a.matchScore));
                break;
            default:
                break;
        }
    }

    private boolean matchText(String haystack, String needle) {
        if (haystack == null || needle == null || needle.isEmpty()) return false;
        String h = f.caseSensitive ? haystack : haystack.toLowerCase(Locale.ROOT);
        String n = f.caseSensitive ? needle : needle.toLowerCase(Locale.ROOT);
        if (!f.wholeWord) return h.contains(n);
        Pattern p = Pattern.compile("(?<!\\p{L})" + Pattern.quote(n) + "(?!\\p{L})");
        return p.matcher(h).find();
    }

    private boolean containsHash(VideoItem v, String normHash) {
        for (String h : v.hashtags) {
            if (h.equalsIgnoreCase(normHash)) return true;
        }
        String low = normHash.toLowerCase(Locale.ROOT);
        return safeLow(v.title).contains(low) || safeLow(v.getBestDescription()).contains(low);
    }

    private static String normalizeHash(String h) {
        String c = h.trim().toLowerCase(Locale.ROOT);
        return c.startsWith("#") ? c : "#" + c;
    }

    private static String extractSnippet(String text, String needle) {
        if (text == null || text.isEmpty() || needle == null || needle.isEmpty()) return "";
        int idx = text.toLowerCase(Locale.ROOT).indexOf(needle.toLowerCase(Locale.ROOT));
        if (idx < 0) return "";
        int start = Math.max(0, idx - 42);
        int end = Math.min(text.length(), idx + needle.length() + 68);
        String sub = text.substring(start, end).replace('\n', ' ').trim();
        return (start > 0 ? "…" : "") + sub + (end < text.length() ? "…" : "");
    }

    private static int calcCapsPercent(String title) {
        if (title == null || title.isEmpty()) return 0;
        int letters = 0, upper = 0;
        for (int i = 0; i < title.length(); i++) {
            char c = title.charAt(i);
            if (Character.isLetter(c)) {
                letters++;
                if (Character.isUpperCase(c)) upper++;
            }
        }
        if (letters < 5) return 0;
        return (upper * 100) / letters;
    }

    private static int calcEmojiCount(String s) {
        if (s == null) return 0;
        int count = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            if (cp >= 0x1F300 && cp <= 0x1FAFF || (cp >= 0x2600 && cp <= 0x27BF)) count++;
            i += Character.charCount(cp);
        }
        return count;
    }

    public static String detectScript(String s) {
        if (s == null || s.isEmpty()) return "latin";
        int latin = 0, dev = 0, cjk = 0, cyr = 0, ara = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            if ((cp >= 0x0041 && cp <= 0x024F)) latin++;
            else if (cp >= 0x0900 && cp <= 0x097F) dev++;
            else if ((cp >= 0x4E00 && cp <= 0x9FFF) || (cp >= 0x3040 && cp <= 0x30FF) || (cp >= 0xAC00 && cp <= 0xD7AF)) cjk++;
            else if (cp >= 0x0400 && cp <= 0x04FF) cyr++;
            else if (cp >= 0x0600 && cp <= 0x06FF) ara++;
            i += Character.charCount(cp);
        }
        int max = Math.max(latin, Math.max(dev, Math.max(cjk, Math.max(cyr, ara))));
        if (max == 0) return "latin";
        if (max == cjk) return "cjk";
        if (max == dev) return "devanagari";
        if (max == cyr) return "cyrillic";
        if (max == ara) return "arabic";
        return "latin";
    }

    public static long parseRelativePublished(String text, long nowMs) {
        if (text == null || text.isEmpty()) return -1;
        String low = text.toLowerCase(Locale.ROOT);
        if (low.contains("just now") || low.contains("moments ago")) return nowMs - 60_000L;
        if (low.contains("today")) return nowMs - 6L * 3_600_000L;
        if (low.contains("yesterday")) return nowMs - 24L * 3_600_000L;
        Matcher m = RELATIVE_AGE.matcher(text);
        if (m.find()) {
            long n = Long.parseLong(m.group(1));
            String u = m.group(2).toLowerCase(Locale.ROOT);
            long ms;
            if (u.startsWith("sec")) ms = n * 1000L;
            else if (u.startsWith("min")) ms = n * 60_000L;
            else if (u.startsWith("h")) ms = n * 3_600_000L;
            else if (u.startsWith("d")) ms = n * 86_400_000L;
            else if (u.startsWith("w")) ms = n * 7L * 86_400_000L;
            else if (u.startsWith("mo")) ms = n * 30L * 86_400_000L;
            else ms = n * 365L * 86_400_000L;
            return nowMs - ms;
        }
        Matcher dm = DATE_TEXT.matcher(text);
        if (dm.find()) {
            for (String p : new String[]{"MMM d, yyyy", "MMMM d, yyyy"}) {
                try {
                    Date d = new SimpleDateFormat(p, Locale.US).parse(dm.group(1));
                    if (d != null) return d.getTime();
                } catch (Exception ignored) {}
            }
        }
        return -1;
    }

    public static long parseIsoDate(String s) {
        if (s == null || s.trim().isEmpty()) return -1;
        Matcher m = ISO_DATE.matcher(s.trim());
        if (!m.find()) return -1;
        String t = m.group(1);
        String[] patterns = {
                "yyyy-MM-dd'T'HH:mm:ssXXX",
                "yyyy-MM-dd'T'HH:mm:ss'Z'",
                "yyyy-MM-dd'T'HH:mm:ss",
                "yyyy-MM-dd'T'HH:mm",
                "yyyy-MM-dd"
        };
        for (String p : patterns) {
            try {
                SimpleDateFormat sdf = new SimpleDateFormat(p, Locale.US);
                if (p.endsWith("'Z'")) sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
                Date d = sdf.parse(t);
                if (d != null) return d.getTime();
            } catch (Exception ignored) {}
        }
        return -1;
    }

    private static String safeLow(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }

    private static String joinList(List<String> list) {
        if (list == null || list.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(s);
        }
        return sb.toString();
    }
}
