package io.ultrafilter.yt;

import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Complete specification for ultra-advanced YouTube search filtering.
 * Serializes to/from JSON for presets, recipes, and Intent extras.
 */
public class FilterSpec {

    // Content modes
    public static final String TYPE_ALL = "all";
    public static final String TYPE_VIDEO = "video";          // Strict: blocks Shorts, lives if desired, playlists, channels
    public static final String TYPE_SHORT = "short";          // Strict: Shorts only
    public static final String TYPE_LIVE = "live";            // Active livestreams
    public static final String TYPE_UPCOMING = "upcoming";    // Upcoming premieres / scheduled lives
    public static final String TYPE_NO_LIVE = "nolive";       // Exclude lives & upcoming
    public static final String TYPE_PLAYLIST = "playlist";
    public static final String TYPE_CHANNEL = "channel";

    // Sort modes
    public static final String SORT_RELEVANCE = "relevance";
    public static final String SORT_NEWEST = "newest";
    public static final String SORT_OLDEST = "oldest";
    public static final String SORT_VIEWS_DESC = "views";
    public static final String SORT_VIEWS_ASC = "least";
    public static final String SORT_DURATION_ASC = "shortest";
    public static final String SORT_DURATION_DESC = "longest";
    public static final String SORT_VELOCITY = "vel";         // views per hour
    public static final String SORT_OUTLIER = "outlier";      // views / subscribers
    public static final String SORT_SCORE = "score";          // keyword/field match score

    // Match scopes
    public static final String SCOPE_ANY = "any";
    public static final String SCOPE_TITLE = "title";
    public static final String SCOPE_DESC = "desc";
    public static final String SCOPE_CHANNEL = "channel";

    // Day-of-week filter
    public static final String DAYS_ALL = "all";
    public static final String DAYS_WEEKDAY = "weekday";
    public static final String DAYS_WEEKEND = "weekend";

    // Script / Language filter on titles
    public static final String SCRIPT_ANY = "any";
    public static final String SCRIPT_LATIN = "latin";
    public static final String SCRIPT_DEVANAGARI = "devanagari";
    public static final String SCRIPT_CJK = "cjk";
    public static final String SCRIPT_CYRILLIC = "cyrillic";
    public static final String SCRIPT_ARABIC = "arabic";
    public static final String SCRIPT_NO_CJK = "no_cjk";

    // Preset metadata
    public String presetName = "";

    // Base query
    public String query = "";

    // A. Keywords, Phrases, Regex & Field Targeting
    public String allWords = "";        // Compulsory words (all must appear)
    public String exactPhrases = "";    // Comma or pipe separated exact phrases
    public String anyWords = "";        // At least one must appear
    public String excludeWords = "";    // Exclude across all checked fields
    public String regexPattern = "";    // Raw Java regex
    public String keywordScope = SCOPE_ANY; // Scope for allWords / anyWords / exactPhrases
    public boolean wholeWord = false;
    public boolean caseSensitive = false;

    // Targeted fields
    public String titleMust = "";       // Must appear in TITLE
    public String descMust = "";        // Must appear in FULL DESCRIPTION (triggers Deep Scan)
    public String channelMust = "";     // Must appear in CHANNEL NAME / HANDLE
    public String channelAllow = "";    // Comma-separated channel names / @handles / UC IDs
    public String channelBlock = "";    // Comma-separated extra channel blocks for this search
    public String hashtagsMust = "";    // Must contain ALL hashtags (#foo,#bar or foo,bar)
    public String hashtagsAny = "";     // Must contain ANY hashtag
    public String hashtagsBlock = "";   // Exclude hashtags
    public String seoTagsMust = "";     // Hidden videoDetails.keywords (triggers Deep Scan)
    public String seoTagsBlock = "";
    public String linksMust = "";       // External URLs/domains in description (e.g. github.com)
    public String linksBlock = "";      // Exclude domains (e.g. amzn.to, bit.ly)
    public String chapterMust = "";     // Must appear in video chapters (timestamps)
    public String captionMust = "";     // Must be spoken in transcript/captions (Deep Scan + Captions)

    // B. Date, Time & Interval
    public long afterEpochMs = -1L;     // Exact publish start timestamp (ms)
    public long beforeEpochMs = -1L;    // Exact publish end timestamp (ms)
    public int lastMinutes = 0;         // Quick interval: published within last N minutes (0 = off)
    public int minAgeMinutes = 0;       // Minimum age in minutes (e.g. older than 3 days)
    public int todStartMin = -1;        // Local time-of-day start in minutes from midnight (0..1439)
    public int todEndMin = -1;          // Local time-of-day end in minutes from midnight (0..1439)
    public String daysFilter = DAYS_ALL;

    // C. Format, Duration, Quality & Category
    public String contentType = TYPE_ALL;
    public int minDurationSec = -1;     // -1 = off
    public int maxDurationSec = -1;     // -1 = off
    public boolean strictShortsCheck = true; // In VIDEOS ONLY, also drop vertical <=180s heuristic
    public boolean feat4K = false;
    public boolean featHD = false;
    public boolean featHDR = false;
    public boolean featCC = false;              // Subtitles / CC
    public boolean featCreativeCommons = false;
    public boolean feat360 = false;
    public boolean featVR180 = false;
    public boolean feat3D = false;
    public boolean featLocation = false;
    public String categoryFilter = "";  // e.g. Education, Science & Technology, Music, Gaming

    // D. Audience, Channel Metrics & Language
    public long minViews = -1L;
    public long maxViews = -1L;
    public double minViewsPerHour = -1.0;
    public long minSubs = -1L;          // Triggers subs lookup
    public long maxSubs = -1L;
    public double minOutlier = -1.0;    // views / subs ratio
    public String regionGl = "";        // e.g. US, IN, GB, JP (blank = default)
    public String langHl = "";          // e.g. en, hi, ja (blank = default)
    public String scriptFilter = SCRIPT_ANY;

    // E. Anti-Noise & Quality Shield
    public int maxCapsPercent = 100;    // 100 = disabled
    public int maxEmojis = -1;          // -1 = disabled
    public boolean hideClickbait = false;
    public boolean hideWatched = false;
    public boolean hideMembersOnly = false;
    public boolean hideMixes = true;

    // F. Execution & Sort
    public String sortBy = SORT_RELEVANCE;
    public int maxPages = 3;            // 1..10 continuation pages
    public boolean deepScan = false;    // Force player API metadata enrichment
    public boolean scanCaptions = false;// Force caption transcript scan
    public boolean scanSubs = false;    // Force channel subscriber lookup
    public boolean useServerHints = true; // Inject closest sp + quotes/-words server-side
    public boolean useWebCookies = false; // Opt-in: attach WebView YouTube session cookies for deeper results

    public FilterSpec copy() {
        return fromJson(toJson());
    }

    public boolean needsDeepScan() {
        return deepScan
                || !descMust.trim().isEmpty()
                || !seoTagsMust.trim().isEmpty()
                || !seoTagsBlock.trim().isEmpty()
                || !linksMust.trim().isEmpty()
                || !linksBlock.trim().isEmpty()
                || !chapterMust.trim().isEmpty()
                || !hashtagsMust.trim().isEmpty()
                || !hashtagsAny.trim().isEmpty()
                || !categoryFilter.trim().isEmpty()
                || todStartMin >= 0
                || todEndMin >= 0
                || !DAYS_ALL.equals(daysFilter)
                || hasExactTimePrecision()
                || needsCaptions();
    }

    public boolean needsCaptions() {
        return scanCaptions || !captionMust.trim().isEmpty();
    }

    public boolean needsSubs() {
        return scanSubs
                || minSubs >= 0
                || maxSubs >= 0
                || minOutlier >= 0
                || SORT_OUTLIER.equals(sortBy);
    }

    public boolean hasExactTimePrecision() {
        if (lastMinutes > 0 && lastMinutes < 24 * 60) return true;
        if (minAgeMinutes > 0 && minAgeMinutes < 24 * 60) return true;
        if (afterEpochMs > 0 && (afterEpochMs % 86400000L) != 0) return true;
        if (beforeEpochMs > 0 && (beforeEpochMs % 86400000L) != 0) return true;
        return false;
    }

    /** Count active non-default filter constraints for badge display. */
    public int countActiveFilters() {
        int c = 0;
        if (!allWords.trim().isEmpty()) c++;
        if (!exactPhrases.trim().isEmpty()) c++;
        if (!anyWords.trim().isEmpty()) c++;
        if (!excludeWords.trim().isEmpty()) c++;
        if (!regexPattern.trim().isEmpty()) c++;
        if (!titleMust.trim().isEmpty()) c++;
        if (!descMust.trim().isEmpty()) c++;
        if (!channelMust.trim().isEmpty()) c++;
        if (!channelAllow.trim().isEmpty()) c++;
        if (!channelBlock.trim().isEmpty()) c++;
        if (!hashtagsMust.trim().isEmpty()) c++;
        if (!hashtagsAny.trim().isEmpty()) c++;
        if (!hashtagsBlock.trim().isEmpty()) c++;
        if (!seoTagsMust.trim().isEmpty()) c++;
        if (!seoTagsBlock.trim().isEmpty()) c++;
        if (!linksMust.trim().isEmpty()) c++;
        if (!linksBlock.trim().isEmpty()) c++;
        if (!chapterMust.trim().isEmpty()) c++;
        if (!captionMust.trim().isEmpty()) c++;
        if (afterEpochMs > 0) c++;
        if (beforeEpochMs > 0) c++;
        if (lastMinutes > 0) c++;
        if (minAgeMinutes > 0) c++;
        if (todStartMin >= 0 || todEndMin >= 0) c++;
        if (!DAYS_ALL.equals(daysFilter)) c++;
        if (!TYPE_ALL.equals(contentType)) c++;
        if (minDurationSec >= 0 || maxDurationSec >= 0) c++;
        if (feat4K) c++;
        if (featHD) c++;
        if (featHDR) c++;
        if (featCC) c++;
        if (featCreativeCommons) c++;
        if (feat360) c++;
        if (featVR180) c++;
        if (feat3D) c++;
        if (featLocation) c++;
        if (!categoryFilter.trim().isEmpty()) c++;
        if (minViews >= 0 || maxViews >= 0) c++;
        if (minViewsPerHour >= 0) c++;
        if (minSubs >= 0 || maxSubs >= 0) c++;
        if (minOutlier >= 0) c++;
        if (!regionGl.trim().isEmpty()) c++;
        if (!langHl.trim().isEmpty()) c++;
        if (!SCRIPT_ANY.equals(scriptFilter)) c++;
        if (maxCapsPercent < 100) c++;
        if (maxEmojis >= 0) c++;
        if (hideClickbait) c++;
        if (hideWatched) c++;
        if (hideMembersOnly) c++;
        if (!SORT_RELEVANCE.equals(sortBy)) c++;
        if (deepScan) c++;
        if (scanCaptions) c++;
        if (scanSubs) c++;
        return c;
    }

    /** Compute effective query sent to YouTube InnerTube with optional server hints. */
    public String buildServerQuery() {
        StringBuilder sb = new StringBuilder();
        String base = query.trim();
        if (!base.isEmpty()) sb.append(base);
        if (useServerHints) {
            for (String w : splitTokens(allWords)) {
                if (!containsIgnoreCase(sb.toString(), w)) appendSpace(sb, w);
            }
            for (String p : splitList(exactPhrases)) {
                String clean = p.replace("\"", "").trim();
                if (!clean.isEmpty()) appendSpace(sb, "\"" + clean + "\"");
            }
            for (String w : splitTokens(titleMust)) {
                if (!containsIgnoreCase(sb.toString(), w)) appendSpace(sb, w);
            }
            for (String h : splitList(hashtagsMust)) {
                String tag = h.startsWith("#") ? h : "#" + h;
                if (!containsIgnoreCase(sb.toString(), tag)) appendSpace(sb, tag);
            }
            for (String w : splitTokens(excludeWords)) {
                if (!w.startsWith("-")) appendSpace(sb, "-" + w);
            }
        }
        String res = sb.toString().trim();
        return res.isEmpty() ? base : res;
    }

    private static void appendSpace(StringBuilder sb, String s) {
        if (sb.length() > 0) sb.append(' ');
        sb.append(s);
    }

    /**
     * Build real YouTube InnerTube Base64 Protobuf `sp` parameter.
     * Field 1 (varint): sort (0=relevance, 1=rating, 2=date, 3=views)
     * Field 2 (message): filters
     *   sub 1 (varint): upload date (1=hour, 2=today, 3=week, 4=month, 5=year)
     *   sub 2 (varint): type (1=video, 2=channel, 3=playlist, 4=movie)
     *   sub 3 (varint): duration (1=<4m, 2=>20m, 3=4-20m)
     *   sub 4 (varint): HD=1
     *   sub 5 (varint): Subtitles/CC=1
     *   sub 6 (varint): Creative Commons=1
     *   sub 7 (varint): 3D=1
     *   sub 8 (varint): Live=1
     *   sub 9 (varint): Purchased=1
     *   sub 14 (varint): 4K=1
     *   sub 15 (varint): 360=1
     *   sub 23 (varint): Location=1
     *   sub 25 (varint): HDR=1
     *   sub 26 (varint): VR180=1
     */
    public String buildSpParam() {
        if (!useServerHints) return "";

        int sortCode = 0;
        if (SORT_NEWEST.equals(sortBy)) sortCode = 2;
        else if (SORT_VIEWS_DESC.equals(sortBy)) sortCode = 3;

        int uploadCode = getSuggestedUploadCode();

        int typeCode = 0;
        if (TYPE_VIDEO.equals(contentType) || TYPE_NO_LIVE.equals(contentType)) typeCode = 1;
        else if (TYPE_CHANNEL.equals(contentType)) typeCode = 2;
        else if (TYPE_PLAYLIST.equals(contentType)) typeCode = 3;
        else if (TYPE_LIVE.equals(contentType)) typeCode = 1;
        // For TYPE_SHORT, keep typeCode=0 so Shorts aren't stripped server-side!

        return buildSpParamWithOverrides(sortCode, uploadCode, typeCode);
    }

    public int getSuggestedUploadCode() {
        long now = System.currentTimeMillis();
        long effAfter = afterEpochMs;
        if (lastMinutes > 0) {
            long calc = now - lastMinutes * 60_000L;
            if (effAfter < 0 || calc > effAfter) effAfter = calc;
        }
        if (effAfter > 0) {
            long ageMin = Math.max(0, (now - effAfter) / 60_000L);
            if (ageMin <= 65) return 1;                 // Last hour
            else if (ageMin <= 24 * 60 + 60) return 2;  // Today
            else if (ageMin <= 7 * 24 * 60 + 120) return 3;   // This week
            else if (ageMin <= 32 * 24 * 60 + 1440) return 4; // This month
            else if (ageMin <= 366 * 24 * 60 + 1440) return 5;// This year
        }
        return 0;
    }

    public String buildSpParamWithOverrides(int sortCode, int uploadCode, int typeCode) {
        int durCode = 0;
        if (maxDurationSec >= 0 && maxDurationSec <= 240 && minDurationSec < 0) durCode = 1;
        else if (minDurationSec >= 1200) durCode = 2;
        else if (minDurationSec >= 240 && maxDurationSec > 0 && maxDurationSec <= 1200) durCode = 3;

        ByteArrayOutputStream inner = new ByteArrayOutputStream();
        if (uploadCode > 0) writeVarintField(inner, 1, uploadCode);
        if (typeCode > 0) writeVarintField(inner, 2, typeCode);
        if (durCode > 0) writeVarintField(inner, 3, durCode);
        if (featHD) writeVarintField(inner, 4, 1);
        if (featCC) writeVarintField(inner, 5, 1);
        if (featCreativeCommons) writeVarintField(inner, 6, 1);
        if (feat3D) writeVarintField(inner, 7, 1);
        if (TYPE_LIVE.equals(contentType)) writeVarintField(inner, 8, 1);
        if (feat4K) writeVarintField(inner, 14, 1);
        if (feat360) writeVarintField(inner, 15, 1);
        if (featLocation) writeVarintField(inner, 23, 1);
        if (featHDR) writeVarintField(inner, 25, 1);
        if (featVR180) writeVarintField(inner, 26, 1);

        byte[] innerBytes = inner.toByteArray();
        if (sortCode == 0 && innerBytes.length == 0) return "";

        ByteArrayOutputStream outer = new ByteArrayOutputStream();
        if (sortCode > 0) writeVarintField(outer, 1, sortCode);
        if (innerBytes.length > 0) {
            writeVarint(outer, (2 << 3) | 2);
            writeVarint(outer, innerBytes.length);
            outer.write(innerBytes, 0, innerBytes.length);
        }
        return Base64.encodeToString(outer.toByteArray(), Base64.NO_WRAP);
    }

    private static void writeVarintField(ByteArrayOutputStream out, int field, int val) {
        writeVarint(out, (field << 3));
        writeVarint(out, val);
    }

    private static void writeVarint(ByteArrayOutputStream out, int val) {
        int v = val;
        while ((v & ~0x7F) != 0) {
            out.write((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out.write(v);
    }

    public static List<String> splitTokens(String s) {
        List<String> out = new ArrayList<>();
        if (s == null) return out;
        String trimmed = s.trim();
        if (trimmed.isEmpty()) return out;
        for (String p : trimmed.split("[,;\\s]+")) {
            String t = p.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    public static List<String> splitList(String s) {
        List<String> out = new ArrayList<>();
        if (s == null) return out;
        String trimmed = s.trim();
        if (trimmed.isEmpty()) return out;
        for (String p : trimmed.split("[,;|\\n]+")) {
            String t = p.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    private static boolean containsIgnoreCase(String haystack, String needle) {
        return haystack.toLowerCase().contains(needle.toLowerCase());
    }

    public JSONObject toJson() {
        JSONObject j = new JSONObject();
        try {
            j.put("presetName", presetName);
            j.put("query", query);
            j.put("allWords", allWords);
            j.put("exactPhrases", exactPhrases);
            j.put("anyWords", anyWords);
            j.put("excludeWords", excludeWords);
            j.put("regexPattern", regexPattern);
            j.put("keywordScope", keywordScope);
            j.put("wholeWord", wholeWord);
            j.put("caseSensitive", caseSensitive);
            j.put("titleMust", titleMust);
            j.put("descMust", descMust);
            j.put("channelMust", channelMust);
            j.put("channelAllow", channelAllow);
            j.put("channelBlock", channelBlock);
            j.put("hashtagsMust", hashtagsMust);
            j.put("hashtagsAny", hashtagsAny);
            j.put("hashtagsBlock", hashtagsBlock);
            j.put("seoTagsMust", seoTagsMust);
            j.put("seoTagsBlock", seoTagsBlock);
            j.put("linksMust", linksMust);
            j.put("linksBlock", linksBlock);
            j.put("chapterMust", chapterMust);
            j.put("captionMust", captionMust);
            j.put("afterEpochMs", afterEpochMs);
            j.put("beforeEpochMs", beforeEpochMs);
            j.put("lastMinutes", lastMinutes);
            j.put("minAgeMinutes", minAgeMinutes);
            j.put("todStartMin", todStartMin);
            j.put("todEndMin", todEndMin);
            j.put("daysFilter", daysFilter);
            j.put("contentType", contentType);
            j.put("minDurationSec", minDurationSec);
            j.put("maxDurationSec", maxDurationSec);
            j.put("strictShortsCheck", strictShortsCheck);
            j.put("feat4K", feat4K);
            j.put("featHD", featHD);
            j.put("featHDR", featHDR);
            j.put("featCC", featCC);
            j.put("featCreativeCommons", featCreativeCommons);
            j.put("feat360", feat360);
            j.put("featVR180", featVR180);
            j.put("feat3D", feat3D);
            j.put("featLocation", featLocation);
            j.put("categoryFilter", categoryFilter);
            j.put("minViews", minViews);
            j.put("maxViews", maxViews);
            j.put("minViewsPerHour", minViewsPerHour);
            j.put("minSubs", minSubs);
            j.put("maxSubs", maxSubs);
            j.put("minOutlier", minOutlier);
            j.put("regionGl", regionGl);
            j.put("langHl", langHl);
            j.put("scriptFilter", scriptFilter);
            j.put("maxCapsPercent", maxCapsPercent);
            j.put("maxEmojis", maxEmojis);
            j.put("hideClickbait", hideClickbait);
            j.put("hideWatched", hideWatched);
            j.put("hideMembersOnly", hideMembersOnly);
            j.put("hideMixes", hideMixes);
            j.put("sortBy", sortBy);
            j.put("maxPages", maxPages);
            j.put("deepScan", deepScan);
            j.put("scanCaptions", scanCaptions);
            j.put("scanSubs", scanSubs);
            j.put("useServerHints", useServerHints);
            j.put("useWebCookies", useWebCookies);
        } catch (Exception ignored) {}
        return j;
    }

    public static FilterSpec fromJson(JSONObject j) {
        FilterSpec f = new FilterSpec();
        if (j == null) return f;
        f.presetName = j.optString("presetName", "");
        f.query = j.optString("query", "");
        f.allWords = j.optString("allWords", "");
        f.exactPhrases = j.optString("exactPhrases", "");
        f.anyWords = j.optString("anyWords", "");
        f.excludeWords = j.optString("excludeWords", "");
        f.regexPattern = j.optString("regexPattern", "");
        f.keywordScope = j.optString("keywordScope", SCOPE_ANY);
        f.wholeWord = j.optBoolean("wholeWord", false);
        f.caseSensitive = j.optBoolean("caseSensitive", false);
        f.titleMust = j.optString("titleMust", "");
        f.descMust = j.optString("descMust", "");
        f.channelMust = j.optString("channelMust", "");
        f.channelAllow = j.optString("channelAllow", "");
        f.channelBlock = j.optString("channelBlock", "");
        f.hashtagsMust = j.optString("hashtagsMust", "");
        f.hashtagsAny = j.optString("hashtagsAny", "");
        f.hashtagsBlock = j.optString("hashtagsBlock", "");
        f.seoTagsMust = j.optString("seoTagsMust", "");
        f.seoTagsBlock = j.optString("seoTagsBlock", "");
        f.linksMust = j.optString("linksMust", "");
        f.linksBlock = j.optString("linksBlock", "");
        f.chapterMust = j.optString("chapterMust", "");
        f.captionMust = j.optString("captionMust", "");
        f.afterEpochMs = j.optLong("afterEpochMs", -1L);
        f.beforeEpochMs = j.optLong("beforeEpochMs", -1L);
        f.lastMinutes = j.optInt("lastMinutes", 0);
        f.minAgeMinutes = j.optInt("minAgeMinutes", 0);
        f.todStartMin = j.optInt("todStartMin", -1);
        f.todEndMin = j.optInt("todEndMin", -1);
        f.daysFilter = j.optString("daysFilter", DAYS_ALL);
        f.contentType = j.optString("contentType", TYPE_ALL);
        f.minDurationSec = j.optInt("minDurationSec", -1);
        f.maxDurationSec = j.optInt("maxDurationSec", -1);
        f.strictShortsCheck = j.optBoolean("strictShortsCheck", true);
        f.feat4K = j.optBoolean("feat4K", false);
        f.featHD = j.optBoolean("featHD", false);
        f.featHDR = j.optBoolean("featHDR", false);
        f.featCC = j.optBoolean("featCC", false);
        f.featCreativeCommons = j.optBoolean("featCreativeCommons", false);
        f.feat360 = j.optBoolean("feat360", false);
        f.featVR180 = j.optBoolean("featVR180", false);
        f.feat3D = j.optBoolean("feat3D", false);
        f.featLocation = j.optBoolean("featLocation", false);
        f.categoryFilter = j.optString("categoryFilter", "");
        f.minViews = j.optLong("minViews", -1L);
        f.maxViews = j.optLong("maxViews", -1L);
        f.minViewsPerHour = j.optDouble("minViewsPerHour", -1.0);
        f.minSubs = j.optLong("minSubs", -1L);
        f.maxSubs = j.optLong("maxSubs", -1L);
        f.minOutlier = j.optDouble("minOutlier", -1.0);
        f.regionGl = j.optString("regionGl", "");
        f.langHl = j.optString("langHl", "");
        f.scriptFilter = j.optString("scriptFilter", SCRIPT_ANY);
        f.maxCapsPercent = j.optInt("maxCapsPercent", 100);
        f.maxEmojis = j.optInt("maxEmojis", -1);
        f.hideClickbait = j.optBoolean("hideClickbait", false);
        f.hideWatched = j.optBoolean("hideWatched", false);
        f.hideMembersOnly = j.optBoolean("hideMembersOnly", false);
        f.hideMixes = j.optBoolean("hideMixes", true);
        f.sortBy = j.optString("sortBy", SORT_RELEVANCE);
        f.maxPages = Math.max(1, Math.min(10, j.optInt("maxPages", 3)));
        f.deepScan = j.optBoolean("deepScan", false);
        f.scanCaptions = j.optBoolean("scanCaptions", false);
        f.scanSubs = j.optBoolean("scanSubs", false);
        f.useServerHints = j.optBoolean("useServerHints", true);
        f.useWebCookies = j.optBoolean("useWebCookies", false);
        return f;
    }

    /** Built-in power-user Lenses (one-tap presets). */
    public static List<FilterSpec> builtInPresets() {
        List<FilterSpec> list = new ArrayList<>();

        FilterSpec videos = new FilterSpec();
        videos.presetName = "Videos Only";
        videos.contentType = TYPE_VIDEO;
        videos.strictShortsCheck = true;
        videos.hideMixes = true;
        videos.maxPages = 3;
        list.add(videos);

        FilterSpec shorts = new FilterSpec();
        shorts.presetName = "Shorts Only";
        shorts.contentType = TYPE_SHORT;
        shorts.maxDurationSec = 180;
        shorts.maxPages = 4;
        list.add(shorts);

        FilterSpec deep = new FilterSpec();
        deep.presetName = "Deep Tutorials";
        deep.contentType = TYPE_VIDEO;
        deep.minDurationSec = 12 * 60;
        deep.hideClickbait = true;
        deep.maxCapsPercent = 50;
        deep.maxEmojis = 2;
        deep.deepScan = true;
        deep.sortBy = SORT_SCORE;
        deep.maxPages = 4;
        list.add(deep);

        FilterSpec breaking = new FilterSpec();
        breaking.presetName = "Breaking <6h";
        breaking.lastMinutes = 360;
        breaking.sortBy = SORT_NEWEST;
        breaking.deepScan = true;
        breaking.maxPages = 4;
        list.add(breaking);

        FilterSpec gems = new FilterSpec();
        gems.presetName = "Hidden Gems";
        gems.contentType = TYPE_VIDEO;
        gems.minDurationSec = 6 * 60;
        gems.minViews = 1000;
        gems.maxViews = 75000;
        gems.minSubs = -1;
        gems.maxSubs = 50000;
        gems.scanSubs = true;
        gems.hideClickbait = true;
        gems.sortBy = SORT_OUTLIER;
        gems.maxPages = 5;
        list.add(gems);

        FilterSpec outlier = new FilterSpec();
        outlier.presetName = "Outlier Viral 3x";
        outlier.contentType = TYPE_VIDEO;
        outlier.minOutlier = 3.0;
        outlier.scanSubs = true;
        outlier.minViews = 5000;
        outlier.sortBy = SORT_OUTLIER;
        outlier.maxPages = 5;
        list.add(outlier);

        FilterSpec vel = new FilterSpec();
        vel.presetName = "Fast Rising";
        vel.lastMinutes = 7 * 24 * 60;
        vel.minViewsPerHour = 100;
        vel.sortBy = SORT_VELOCITY;
        vel.maxPages = 4;
        list.add(vel);

        FilterSpec github = new FilterSpec();
        github.presetName = "Has GitHub Link";
        github.contentType = TYPE_VIDEO;
        github.linksMust = "github.com";
        github.deepScan = true;
        github.maxPages = 5;
        list.add(github);

        FilterSpec cc4k = new FilterSpec();
        cc4k.presetName = "4K Creative Commons";
        cc4k.contentType = TYPE_VIDEO;
        cc4k.feat4K = true;
        cc4k.featCreativeCommons = true;
        cc4k.maxPages = 3;
        list.add(cc4k);

        FilterSpec lives = new FilterSpec();
        lives.presetName = "Live Now";
        lives.contentType = TYPE_LIVE;
        lives.maxPages = 3;
        list.add(lives);

        return list;
    }

    public static List<String> buildClickbaitPhrases() {
        return Arrays.asList(
                "you won't believe", "you wont believe", "gone wrong", "not clickbait",
                "shocking truth", "doctors hate", "insane reaction", "must watch",
                "mind blown", "watch before deleted", "destroyed", "exposed!!",
                "i quit", "we need to talk", "final warning", "changes everything"
        );
    }

    public static String presetsToJson(List<FilterSpec> list) {
        JSONArray arr = new JSONArray();
        for (FilterSpec f : list) arr.put(f.toJson());
        return arr.toString();
    }

    public static List<FilterSpec> presetsFromJson(String raw) {
        List<FilterSpec> out = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                out.add(fromJson(arr.optJSONObject(i)));
            }
        } catch (Exception ignored) {}
        return out;
    }
}
