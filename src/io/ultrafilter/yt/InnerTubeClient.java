package io.ultrafilter.yt;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Pure-Java YouTube InnerTube JSON API client with:
 * - Multi-page continuation search + Base64 Protobuf `sp` injection
 * - Modern 2025/2026 renderer parsing (videoRenderer, reelItemRenderer, shortsLockupViewModel, etc.)
 * - Parallel Deep Scan (/youtubei/v1/player) for exact ISO publishDate, full description,
 *   hidden SEO tags, external links, #hashtags, chapters, aspect ratio, category, captions
 * - Channel subscriber count lookup (cached per channelId)
 * - Spoken-word transcript/caption scanner (JSON3 & XML)
 */
public class InnerTubeClient {

    private static final String SEARCH_URL = "https://www.youtube.com/youtubei/v1/search?prettyPrint=false";
    private static final String PLAYER_URL = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false";
    private static final String BROWSE_URL = "https://www.youtube.com/youtubei/v1/browse?prettyPrint=false";
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    private static final Pattern HASH_PATTERN = Pattern.compile("#([\\p{L}\\p{N}_]{2,40})");
    private static final Pattern URL_PATTERN = Pattern.compile("https?://[\\w\\-._~:/?#\\[\\]@!$&'()*+,;=%]+");
    private static final Pattern CHAPTER_PATTERN = Pattern.compile("(?m)^\\s*(?:[-*•]\\s*)?(?:\\(?((?:\\d{1,2}:)?\\d{1,2}:\\d{2})\\)?)\\s*[-–—:|]?\\s*(.{2,90})$");
    private static final Pattern XML_CAP_PATTERN = Pattern.compile("<text\\s+start=\"([\\d.]+)\"[^>]*>(.*?)</text>", Pattern.DOTALL);

    // Process-wide caches so tweaking filters is INSTANT with zero redundant HTTP calls!
    private static final Map<String, VideoItem> DEEP_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Long> SUB_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, List<VideoItem.CaptionHit>> CAP_CACHE = new ConcurrentHashMap<>();

    public interface ProgressListener {
        void onProgress(String status, List<VideoItem> matchedSoFar, int totalScanned);
    }

    public static class SearchOutput {
        public final List<VideoItem> allRaw = new ArrayList<>();
        public final List<VideoItem> matched = new ArrayList<>();
        public final List<VideoItem> newlyAdded = new ArrayList<>();
        public boolean hasMore = false;
        public String error = "";
        public boolean cancelled = false;
    }

    /** Persistent multi-wave pagination session enabling deep infinite scrolling via InnerTube continuations. */
    public static class SearchWave {
        public final String clientName; // "WEB" or "ANDROID"
        public final String sp;
        public final String label;
        public SearchWave(String clientName, String sp, String label) {
            this.clientName = clientName;
            this.sp = sp;
            this.label = label;
        }
    }

    public static class SearchSession {
        public final FilterSpec spec;
        public final String serverQuery;
        public final String sp;
        public final String hl;
        public final String gl;
        public final List<SearchWave> waves = new ArrayList<>();
        public int waveIndex = 0;
        public String continuation = null;
        public String visitorData = null;
        public int consecutiveEmptyPages = 0;
        public boolean hasMore = true;
        public int pagesFetched = 0;
        public final Map<String, VideoItem> seen = new LinkedHashMap<>();

        public SearchSession(FilterSpec spec) {
            this.spec = spec.copy();
            this.serverQuery = this.spec.buildServerQuery();
            this.sp = this.spec.buildSpParam();
            this.hl = this.spec.langHl.trim().isEmpty() ? "en" : this.spec.langHl.trim();
            this.gl = this.spec.regionGl.trim().isEmpty() ? "US" : this.spec.regionGl.trim().toUpperCase(Locale.ROOT);
            buildWaves();
        }

        private void buildWaves() {
            Set<String> seenSp = new LinkedHashSet<>();
            int upload = spec.getSuggestedUploadCode();
            int type = 0;
            if (FilterSpec.TYPE_VIDEO.equals(spec.contentType) || FilterSpec.TYPE_NO_LIVE.equals(spec.contentType)
                    || FilterSpec.TYPE_LIVE.equals(spec.contentType)) type = 1;
            else if (FilterSpec.TYPE_CHANNEL.equals(spec.contentType)) type = 2;
            else if (FilterSpec.TYPE_PLAYLIST.equals(spec.contentType)) type = 3;

            // Wave 0: Exact primary request (WEB)
            waves.add(new SearchWave("WEB", sp, "Primary"));
            seenSp.add("WEB:" + sp);

            if (spec.useServerHints) {
                // Wave 1: Sort by Upload Date (finds fresh niche uploads buried by Relevance!)
                String newestSp = spec.buildSpParamWithOverrides(2, upload, type);
                if (seenSp.add("WEB:" + newestSp)) waves.add(new SearchWave("WEB", newestSp, "Newest"));

                // Wave 2: Sort by View Count
                String viewsSp = spec.buildSpParamWithOverrides(3, upload, type);
                if (seenSp.add("WEB:" + viewsSp)) waves.add(new SearchWave("WEB", viewsSp, "Top Views"));

                // Wave 3: Relax server type to All (client still enforces strict type!)
                if (type != 0) {
                    String allTypeSp = spec.buildSpParamWithOverrides(0, upload, 0);
                    if (seenSp.add("WEB:" + allTypeSp)) waves.add(new SearchWave("WEB", allTypeSp, "All Shelves"));
                }

                // Wave 4: Broader date bucket (client still enforces exact 7d/30d window!)
                if (upload > 0 && upload < 5) {
                    String yearSp = spec.buildSpParamWithOverrides(2, 5, type);
                    if (seenSp.add("WEB:" + yearSp)) waves.add(new SearchWave("WEB", yearSp, "Deep Archive"));
                }

                // Wave 5: ANDROID InnerTube client (matches ReVanced YouTube's mobile ranking!)
                waves.add(new SearchWave("ANDROID", sp, "Mobile Index"));
                if (upload > 0) {
                    String andNewest = spec.buildSpParamWithOverrides(2, upload, type);
                    if (!andNewest.equals(sp)) waves.add(new SearchWave("ANDROID", andNewest, "Mobile Newest"));
                }
            }
        }
    }

    public static void clearCaches() {
        DEEP_CACHE.clear();
        SUB_CACHE.clear();
        CAP_CACHE.clear();
    }

    /**
     * Fetch the next batch of continuation pages across multi-wave deep discovery.
     * Enriches (Deep Scan / Subs / Captions) ONLY newly fetched candidates.
     */
    public SearchOutput fetchNextBatch(
            SearchSession session,
            int maxPagesThisBatch,
            int minNewMatchesGoal,
            Set<String> globalBlocked,
            Set<String> watchedIds,
            AtomicBoolean cancelFlag,
            ProgressListener listener
    ) {
        SearchOutput out = new SearchOutput();
        if (session.serverQuery.isEmpty()) {
            out.error = "Enter a search query first";
            session.hasMore = false;
            return out;
        }
        if (!session.hasMore || session.waveIndex >= session.waves.size()) {
            out.allRaw.addAll(session.seen.values());
            session.hasMore = false;
            out.hasMore = false;
            return out;
        }

        ResultEvaluator evaluator = new ResultEvaluator(session.spec, globalBlocked, watchedIds);
        List<VideoItem> batchRaw = new ArrayList<>();
        boolean doDeep = session.spec.needsDeepScan();
        boolean doSubs = session.spec.needsSubs();
        boolean doCaps = session.spec.needsCaptions();
        int batchNewMatchedCount = 0;

        String cookieHeader = session.spec.useWebCookies ? readWebCookiesSafe() : "";

        try {
            int allowedPages = Math.max(1, Math.min(8, maxPagesThisBatch));
            for (int i = 0; i < allowedPages; i++) {
                if (cancelFlag.get()) { out.cancelled = true; break; }
                if (session.waveIndex >= session.waves.size()) {
                    session.hasMore = false;
                    break;
                }

                SearchWave wave = session.waves.get(session.waveIndex);
                if (listener != null) {
                    listener.onProgress(session.pagesFetched == 0 ? "Loading…" : "Loading more…", out.matched, session.seen.size());
                }

                JSONObject body = new JSONObject();
                body.put("context", "ANDROID".equals(wave.clientName)
                        ? buildAndroidContext(session.hl, session.gl, session.visitorData)
                        : buildWebContext(session.hl, session.gl, session.visitorData));
                if (session.continuation == null || session.continuation.isEmpty()) {
                    body.put("query", session.serverQuery);
                    if (wave.sp != null && !wave.sp.isEmpty()) body.put("params", wave.sp);
                } else {
                    body.put("continuation", session.continuation);
                }

                String resp = httpPostJson(SEARCH_URL, body.toString(), session.hl, session.gl,
                        wave.clientName, session.visitorData, cookieHeader);
                JSONObject json = new JSONObject(resp);
                session.pagesFetched++;

                // Capture visitorData so YouTube keeps a consistent session across deep continuations
                if (session.visitorData == null || session.visitorData.isEmpty()) {
                    JSONObject rc = json.optJSONObject("responseContext");
                    if (rc != null) {
                        String vd = rc.optString("visitorData", "");
                        if (!vd.isEmpty()) session.visitorData = vd;
                    }
                }

                List<VideoItem> pageItems = new ArrayList<>();
                String[] nextCont = new String[]{null};
                extractItemsRecursive(json, pageItems, nextCont);

                int newOnThisPage = 0;
                for (VideoItem item : pageItems) {
                    if (item.id == null || item.id.isEmpty()) continue;
                    String key = item.kind + ":" + item.id;
                    if (!session.seen.containsKey(key)) {
                        VideoItem cached = DEEP_CACHE.get(item.id);
                        if (cached != null) mergeDeepInto(item, cached);
                        if (item.subscriberCount < 0 && !item.channelId.isEmpty() && SUB_CACHE.containsKey(item.channelId)) {
                            item.subscriberCount = SUB_CACHE.get(item.channelId);
                            item.subsScanned = true;
                        }
                        if (CAP_CACHE.containsKey(item.id)) {
                            item.captionHits = new ArrayList<>(CAP_CACHE.get(item.id));
                            item.captionsScanned = true;
                        }
                        session.seen.put(key, item);
                        batchRaw.add(item);
                        newOnThisPage++;
                    }
                }

                if (newOnThisPage == 0) session.consecutiveEmptyPages++;
                else session.consecutiveEmptyPages = 0;

                // Advance to next discovery wave only when current wave truly ends (null/dup token OR 3 empty pages in a row)
                String nc = nextCont[0];
                boolean waveEnded = (nc == null || nc.isEmpty() || nc.equals(session.continuation) || session.consecutiveEmptyPages >= 3);
                if (waveEnded) {
                    session.waveIndex++;
                    session.continuation = null;
                    session.consecutiveEmptyPages = 0;
                    session.hasMore = (session.waveIndex < session.waves.size());
                } else {
                    session.continuation = nc;
                    session.hasMore = true;
                }

                // Stream fast non-deep results immediately as each page arrives
                if (!doDeep && !doSubs && !doCaps) {
                    for (VideoItem v : pageItems) {
                        if (batchRaw.contains(v) && evaluator.matches(v)) {
                            batchNewMatchedCount++;
                        }
                    }
                    if (minNewMatchesGoal > 0 && batchNewMatchedCount >= minNewMatchesGoal) break;
                } else if (batchRaw.size() >= 30 && i >= 0) {
                    // Enough candidates for a crisp parallel deep-scan batch
                    break;
                }

                if (!session.hasMore) break;
            }
        } catch (Exception e) {
            if (session.seen.isEmpty()) {
                out.error = "Unable to load results: " + e.getMessage();
                return out;
            }
            // On transient wave error, step to next wave gracefully instead of aborting everything
            session.waveIndex++;
            session.continuation = null;
            session.hasMore = (session.waveIndex < session.waves.size());
        }

        // Parallel enrichment ONLY for newly discovered candidates in this batch
        if ((doDeep || doSubs || doCaps) && !batchRaw.isEmpty() && !cancelFlag.get()) {
            List<VideoItem> candidates = new ArrayList<>();
            for (VideoItem v : batchRaw) {
                evaluator.computeMetrics(v);
                if (("video".equals(v.kind) || "short".equals(v.kind) || "live".equals(v.kind) || "upcoming".equals(v.kind))
                        && passesPreFilter(v, session.spec)) {
                    candidates.add(v);
                }
            }
            if (candidates.size() > 45) candidates = candidates.subList(0, 45);

            ExecutorService pool = Executors.newFixedThreadPool(6);
            AtomicInteger done = new AtomicInteger(0);
            List<Future<?>> futures = new ArrayList<>();
            final int total = candidates.size();

            for (VideoItem v : candidates) {
                futures.add(pool.submit(() -> {
                    if (cancelFlag.get()) return;
                    try {
                        if (doDeep && !v.deepScanned) deepScanVideo(v, session.hl, session.gl);
                        if (doSubs && !v.subsScanned && !v.channelId.isEmpty()) fetchChannelSubs(v, session.hl, session.gl);
                        if (doCaps && !v.captionsScanned) fetchCaptions(v);
                    } catch (Throwable ignored) {}
                    int n = done.incrementAndGet();
                    if (listener != null && (n % 5 == 0 || n == total)) {
                        listener.onProgress("Loading details…", out.matched, session.seen.size());
                    }
                }));
            }
            for (Future<?> fut : futures) {
                if (cancelFlag.get()) break;
                try { fut.get(); } catch (Exception ignored) {}
            }
            pool.shutdownNow();
        }

        out.allRaw.addAll(session.seen.values());
        for (VideoItem v : batchRaw) {
            if (evaluator.matches(v)) out.newlyAdded.add(v);
        }
        for (VideoItem v : out.allRaw) {
            if (evaluator.matches(v)) out.matched.add(v);
        }
        evaluator.sortResults(out.matched);
        out.hasMore = session.hasMore;
        if (cancelFlag.get()) out.cancelled = true;
        return out;
    }

    public SearchOutput executeSearch(
            FilterSpec spec,
            Set<String> globalBlocked,
            Set<String> watchedIds,
            AtomicBoolean cancelFlag,
            ProgressListener listener
    ) {
        SearchSession session = new SearchSession(spec);
        int pages = Math.max(1, Math.min(10, spec.maxPages));
        return fetchNextBatch(session, pages, 0, globalBlocked, watchedIds, cancelFlag, listener);
    }

    /** Light pre-filter before firing player API calls so Deep Scan stays blazingly fast. */
    private boolean passesPreFilter(VideoItem v, FilterSpec f) {
        if (f.hideMixes && v.isMix) return false;
        if (f.hideMembersOnly && v.isMembersOnly) return false;
        if (FilterSpec.TYPE_VIDEO.equals(f.contentType) && (v.isShortsHeuristic || !"video".equals(v.kind))) return false;
        if (FilterSpec.TYPE_SHORT.equals(f.contentType) && !v.isShortsHeuristic && !"short".equals(v.kind)) return false;
        if (FilterSpec.TYPE_LIVE.equals(f.contentType) && !v.isLive) return false;
        if (FilterSpec.TYPE_NO_LIVE.equals(f.contentType) && (v.isLive || v.isUpcoming)) return false;
        if (f.minDurationSec >= 0 && v.durationSec >= 0 && v.durationSec < f.minDurationSec) return false;
        if (f.maxDurationSec >= 0 && v.durationSec >= 0 && v.durationSec > f.maxDurationSec) return false;
        if (f.minViews >= 0 && v.viewCount >= 0 && v.viewCount < f.minViews) return false;
        if (f.maxViews >= 0 && v.viewCount >= 0 && v.viewCount > f.maxViews) return false;
        String tl = v.title.toLowerCase(Locale.ROOT);
        for (String ex : FilterSpec.splitTokens(f.excludeWords)) {
            if (tl.contains(ex.toLowerCase(Locale.ROOT))) return false;
        }
        for (String tm : FilterSpec.splitList(f.titleMust)) {
            if (!tl.contains(tm.toLowerCase(Locale.ROOT))) return false;
        }
        return true;
    }

    private void deepScanVideo(VideoItem v, String hl, String gl) throws Exception {
        JSONObject body = new JSONObject();
        body.put("context", buildWebContext(hl, gl));
        body.put("videoId", v.id);
        body.put("contentCheckOk", true);
        body.put("racyCheckOk", true);

        String resp = httpPostJson(PLAYER_URL, body.toString(), hl, gl);
        JSONObject root = new JSONObject(resp);

        JSONObject vd = root.optJSONObject("videoDetails");
        if (vd != null) {
            if (v.title.isEmpty()) v.title = vd.optString("title", "");
            if (v.channelId.isEmpty()) v.channelId = vd.optString("channelId", "");
            if (v.channelName.isEmpty()) v.channelName = vd.optString("author", "");
            String desc = vd.optString("shortDescription", "");
            if (!desc.isEmpty()) {
                v.fullDescription = desc;
                extractFromDescription(v, desc);
            }
            long len = vd.optLong("lengthSeconds", -1);
            if (len > 0) {
                v.durationSec = len;
                v.durationText = VideoItem.formatDuration(len);
            }
            long vc = vd.optLong("viewCount", -1);
            if (vc >= 0) {
                v.viewCount = vc;
                v.viewText = VideoItem.formatCount(vc) + " views";
            }
            JSONArray kw = vd.optJSONArray("keywords");
            if (kw != null) {
                for (int i = 0; i < kw.length(); i++) {
                    String k = kw.optString(i, "").trim();
                    if (!k.isEmpty()) v.seoTags.add(k);
                }
            }
            if (vd.optBoolean("isLive", false)) v.isLive = true;
            if (vd.optBoolean("isUpcoming", false)) v.isUpcoming = true;
        }

        JSONObject micro = root.optJSONObject("microformat");
        if (micro != null) {
            JSONObject pm = micro.optJSONObject("playerMicroformatRenderer");
            if (pm != null) {
                String pub = pm.optString("publishDate", pm.optString("uploadDate", ""));
                if (!pub.isEmpty()) {
                    v.publishDateIso = pub;
                    long exact = ResultEvaluator.parseIsoDate(pub);
                    if (exact > 0) {
                        v.publishEpochMs = exact;
                        v.exactTimestamp = true;
                    }
                }
                String cat = pm.optString("category", "");
                if (!cat.isEmpty()) v.category = cat;
                if (v.fullDescription.isEmpty()) {
                    JSONObject dm = pm.optJSONObject("description");
                    String ds = getRunText(dm);
                    if (!ds.isEmpty()) {
                        v.fullDescription = ds;
                        extractFromDescription(v, ds);
                    }
                }
                if (pm.optBoolean("isUnlisted", false)) v.isUnplayable = false;
                if (pm.optBoolean("isShortsEligible", false) && v.durationSec > 0 && v.durationSec <= 180) {
                    v.isShortsHeuristic = true;
                }
            }
        }

        // Aspect ratio from streamingData formats (when available)
        JSONObject sd = root.optJSONObject("streamingData");
        if (sd != null) {
            JSONArray fmts = sd.optJSONArray("adaptiveFormats");
            if (fmts == null) fmts = sd.optJSONArray("formats");
            if (fmts != null) {
                for (int i = 0; i < fmts.length(); i++) {
                    JSONObject fm = fmts.optJSONObject(i);
                    if (fm == null) continue;
                    int w = fm.optInt("width", 0);
                    int h = fm.optInt("height", 0);
                    if (w > 0 && h > 0) {
                        v.videoWidth = Math.max(v.videoWidth, w);
                        v.videoHeight = Math.max(v.videoHeight, h);
                        if (Math.max(w, h) >= 3840 || h >= 2160) v.has4K = true;
                        else if (Math.max(w, h) >= 1280 || h >= 720) v.hasHD = true;
                        if (h > w) v.isVertical = true;
                    }
                }
            }
        }

        // Caption track URL
        JSONObject caps = root.optJSONObject("captions");
        if (caps != null) {
            JSONObject ctr = caps.optJSONObject("playerCaptionsTracklistRenderer");
            if (ctr != null) {
                JSONArray tracks = ctr.optJSONArray("captionTracks");
                if (tracks != null && tracks.length() > 0) {
                    v.hasCC = true;
                    JSONObject best = tracks.optJSONObject(0);
                    for (int i = 0; i < tracks.length(); i++) {
                        JSONObject t = tracks.optJSONObject(i);
                        if (t != null && t.optString("languageCode", "").startsWith("en")) {
                            best = t;
                            if (!"asr".equals(t.optString("kind", ""))) break;
                        }
                    }
                    if (best != null) {
                        v.captionTrackUrl = best.optString("baseUrl", "");
                        v.captionLanguage = best.optString("languageCode", "");
                    }
                }
            }
        }

        v.dedupeLists();
        v.deepScanned = true;
        DEEP_CACHE.put(v.id, v);
    }

    private void fetchChannelSubs(VideoItem v, String hl, String gl) {
        if (SUB_CACHE.containsKey(v.channelId)) {
            v.subscriberCount = SUB_CACHE.get(v.channelId);
            v.subsScanned = true;
            return;
        }
        try {
            JSONObject body = new JSONObject();
            body.put("context", buildWebContext(hl, gl));
            body.put("browseId", v.channelId);
            String resp = httpPostJson(BROWSE_URL, body.toString(), hl, gl);
            long subs = -1;
            Matcher m = Pattern.compile("\"subscriberCountText\"\\s*:\\s*\\{[^}]*\"simpleText\"\\s*:\\s*\"([^\"]+)\"").matcher(resp);
            if (m.find()) {
                subs = parseHumanFromPhrase(m.group(1));
            }
            if (subs < 0) {
                Matcher m2 = Pattern.compile("([\\d.,]+\\s*[KMB]?)\\s+subscribers", Pattern.CASE_INSENSITIVE).matcher(resp);
                if (m2.find()) subs = QueryDslParser.parseHumanCount(m2.group(1));
            }
            if (subs >= 0) {
                v.subscriberCount = subs;
                SUB_CACHE.put(v.channelId, subs);
            }
            v.subsScanned = true;
        } catch (Exception ignored) {}
    }

    private void fetchCaptions(VideoItem v) {
        if (CAP_CACHE.containsKey(v.id)) {
            v.captionHits = new ArrayList<>(CAP_CACHE.get(v.id));
            v.captionsScanned = true;
            return;
        }
        if (v.captionTrackUrl == null || v.captionTrackUrl.isEmpty()) {
            v.captionsScanned = true;
            return;
        }
        try {
            String url = v.captionTrackUrl;
            String xml = httpGet(url);
            List<VideoItem.CaptionHit> hits = new ArrayList<>();
            Matcher m = XML_CAP_PATTERN.matcher(xml);
            while (m.find()) {
                double sec = Double.parseDouble(m.group(1));
                String text = unescapeHtml(m.group(2).replaceAll("<[^>]+>", " ").trim());
                if (!text.isEmpty()) hits.add(new VideoItem.CaptionHit((int) sec, text));
            }
            v.captionHits = hits;
            v.captionsScanned = true;
            CAP_CACHE.put(v.id, hits);
        } catch (Exception ignored) {}
    }

    private static void mergeDeepInto(VideoItem dst, VideoItem cached) {
        dst.deepScanned = cached.deepScanned;
        if (!cached.fullDescription.isEmpty()) dst.fullDescription = cached.fullDescription;
        if (!cached.publishDateIso.isEmpty()) {
            dst.publishDateIso = cached.publishDateIso;
            dst.publishEpochMs = cached.publishEpochMs;
            dst.exactTimestamp = cached.exactTimestamp;
        }
        if (!cached.category.isEmpty()) dst.category = cached.category;
        if (cached.durationSec > 0) { dst.durationSec = cached.durationSec; dst.durationText = cached.durationText; }
        if (cached.viewCount >= 0) dst.viewCount = cached.viewCount;
        if (!cached.seoTags.isEmpty()) dst.seoTags = new ArrayList<>(cached.seoTags);
        if (!cached.externalLinks.isEmpty()) dst.externalLinks = new ArrayList<>(cached.externalLinks);
        if (!cached.hashtags.isEmpty()) {
            for (String h : cached.hashtags) dst.addHashtag(h);
        }
        if (!cached.chapters.isEmpty()) dst.chapters = new ArrayList<>(cached.chapters);
        if (!cached.captionTrackUrl.isEmpty()) dst.captionTrackUrl = cached.captionTrackUrl;
        if (cached.hasCC) dst.hasCC = true;
        if (cached.has4K) dst.has4K = true;
        if (cached.hasHD) dst.hasHD = true;
        if (cached.videoWidth > 0) { dst.videoWidth = cached.videoWidth; dst.videoHeight = cached.videoHeight; dst.isVertical = cached.isVertical; }
    }

    private static void extractFromDescription(VideoItem v, String desc) {
        Matcher hm = HASH_PATTERN.matcher(desc);
        while (hm.find()) v.addHashtag(hm.group(1));

        Matcher um = URL_PATTERN.matcher(desc);
        while (um.find()) v.externalLinks.add(um.group());

        Matcher cm = CHAPTER_PATTERN.matcher(desc);
        while (cm.find()) {
            long sec = QueryDslParser.parseDurationSeconds(cm.group(1));
            String title = cm.group(2).trim();
            if (sec >= 0 && title.length() >= 2 && v.chapters.size() < 80) {
                v.chapters.add(new VideoItem.Chapter((int) sec, title));
            }
        }
    }

    // ---- Recursive InnerTube search JSON parser ----

    private void extractItemsRecursive(Object node, List<VideoItem> out, String[] nextCont) {
        if (node == null) return;
        if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                extractItemsRecursive(arr.opt(i), out, nextCont);
            }
            return;
        }
        if (!(node instanceof JSONObject)) return;
        JSONObject obj = (JSONObject) node;

        if (obj.has("continuationItemRenderer") && nextCont[0] == null) {
            JSONObject cir = obj.optJSONObject("continuationItemRenderer");
            if (cir != null) {
                JSONObject ce = cir.optJSONObject("continuationEndpoint");
                if (ce != null) {
                    JSONObject cc = ce.optJSONObject("continuationCommand");
                    if (cc != null) {
                        String tok = cc.optString("token", "");
                        if (!tok.isEmpty()) nextCont[0] = tok;
                    }
                }
            }
        }

        if (obj.has("videoRenderer")) {
            VideoItem v = parseVideoRenderer(obj.optJSONObject("videoRenderer"));
            if (v != null) out.add(v);
            return;
        }
        if (obj.has("reelItemRenderer")) {
            VideoItem v = parseReelItem(obj.optJSONObject("reelItemRenderer"));
            if (v != null) out.add(v);
            return;
        }
        if (obj.has("shortsLockupViewModel")) {
            VideoItem v = parseShortsLockup(obj.optJSONObject("shortsLockupViewModel"));
            if (v != null) out.add(v);
            return;
        }
        if (obj.has("playlistRenderer")) {
            VideoItem v = parsePlaylistRenderer(obj.optJSONObject("playlistRenderer"));
            if (v != null) out.add(v);
            return;
        }
        if (obj.has("channelRenderer")) {
            VideoItem v = parseChannelRenderer(obj.optJSONObject("channelRenderer"));
            if (v != null) out.add(v);
            return;
        }
        if (obj.has("radioRenderer")) {
            // Mix auto-playlists -> mark as mix so hideMixes drops them
            return;
        }

        JSONArray names = obj.names();
        if (names == null) return;
        for (int i = 0; i < names.length(); i++) {
            String k = names.optString(i);
            if ("adSlotRenderer".equals(k) || "promotedSparklesWebRenderer".equals(k)
                    || "searchPyvRenderer".equals(k) || "statementBannerRenderer".equals(k)) {
                continue; // Naturally drop sponsored ads!
            }
            extractItemsRecursive(obj.opt(k), out, nextCont);
        }
    }

    private VideoItem parseVideoRenderer(JSONObject r) {
        if (r == null) return null;
        String id = r.optString("videoId", "");
        if (id.isEmpty()) return null;

        VideoItem v = new VideoItem();
        v.kind = "video";
        v.id = id;
        v.title = getRunText(r.optJSONObject("title"));
        v.url = "https://www.youtube.com/watch?v=" + id;

        // Check navigationEndpoint for shorts URL
        JSONObject nav = r.optJSONObject("navigationEndpoint");
        if (nav != null) {
            if (nav.has("reelWatchEndpoint")) {
                v.kind = "short";
                v.isShortsHeuristic = true;
            }
            JSONObject cmd = nav.optJSONObject("commandMetadata");
            if (cmd != null) {
                JSONObject wcm = cmd.optJSONObject("webCommandMetadata");
                if (wcm != null && wcm.optString("url", "").contains("/shorts/")) {
                    v.kind = "short";
                    v.isShortsHeuristic = true;
                }
            }
        }

        // Thumbnails
        JSONObject th = r.optJSONObject("thumbnail");
        if (th != null) {
            JSONArray thumbs = th.optJSONArray("thumbnails");
            if (thumbs != null && thumbs.length() > 0) {
                JSONObject t = thumbs.optJSONObject(thumbs.length() - 1);
                if (t != null) {
                    v.thumbnailUrl = t.optString("url", "");
                    v.thumbWidth = t.optInt("width", 0);
                    v.thumbHeight = t.optInt("height", 0);
                }
            }
        }

        // Channel info
        JSONObject owner = r.optJSONObject("ownerText");
        if (owner == null) owner = r.optJSONObject("longBylineText");
        if (owner != null) {
            v.channelName = getRunText(owner);
            JSONArray runs = owner.optJSONArray("runs");
            if (runs != null && runs.length() > 0) {
                JSONObject ne = runs.optJSONObject(0).optJSONObject("navigationEndpoint");
                if (ne != null) {
                    JSONObject be = ne.optJSONObject("browseEndpoint");
                    if (be != null) {
                        v.channelId = be.optString("browseId", "");
                        v.channelHandle = be.optString("canonicalBaseUrl", "").replaceFirst("^/", "");
                    }
                }
            }
        }
        // Channel circular avatar
        JSONObject ctsr = r.optJSONObject("channelThumbnailSupportedRenderers");
        if (ctsr != null) {
            JSONObject ctwl = ctsr.optJSONObject("channelThumbnailWithLinkRenderer");
            if (ctwl != null) {
                JSONObject ct = ctwl.optJSONObject("thumbnail");
                if (ct != null) {
                    JSONArray carr = ct.optJSONArray("thumbnails");
                    if (carr != null && carr.length() > 0) {
                        String av = carr.optJSONObject(0).optString("url", "");
                        if (av.startsWith("//")) av = "https:" + av;
                        v.channelAvatarUrl = av;
                    }
                }
            }
        }

        // Description snippet (detailedMetadataSnippets preferred)
        JSONArray dmSnip = r.optJSONArray("detailedMetadataSnippets");
        if (dmSnip != null && dmSnip.length() > 0) {
            JSONObject s0 = dmSnip.optJSONObject(0);
            if (s0 != null) v.descriptionSnippet = getRunText(s0.optJSONObject("snippetText"));
        }
        if (v.descriptionSnippet.isEmpty()) {
            v.descriptionSnippet = getRunText(r.optJSONObject("descriptionSnippet"));
        }
        if (!v.descriptionSnippet.isEmpty()) extractFromDescription(v, v.descriptionSnippet);
        Matcher thm = HASH_PATTERN.matcher(v.title);
        while (thm.find()) v.addHashtag(thm.group(1));

        // Duration
        v.durationText = getRunText(r.optJSONObject("lengthText"));
        v.durationSec = QueryDslParser.parseDurationSeconds(v.durationText);

        // Views & publish date
        v.viewText = getRunText(r.optJSONObject("viewCountText"));
        v.viewCount = parseHumanFromPhrase(v.viewText);
        v.publishedText = getRunText(r.optJSONObject("publishedTimeText"));

        // Upcoming
        if (r.has("upcomingEventData")) {
            v.isUpcoming = true;
            v.kind = "upcoming";
            JSONObject ued = r.optJSONObject("upcomingEventData");
            long st = ued != null ? ued.optLong("startTime", 0) : 0;
            if (st > 0) {
                v.publishEpochMs = st * 1000L;
                v.exactTimestamp = true;
            }
        }

        // Badges (4K, HDR, HD, CC, Live, Members-only, Creative Commons, 360)
        JSONArray badges = r.optJSONArray("badges");
        if (badges != null) {
            for (int i = 0; i < badges.length(); i++) {
                JSONObject b = badges.optJSONObject(i);
                if (b == null) continue;
                JSONObject mbr = b.optJSONObject("metadataBadgeRenderer");
                if (mbr == null) continue;
                String lbl = mbr.optString("label", "").toLowerCase(Locale.ROOT);
                String style = mbr.optString("style", "").toLowerCase(Locale.ROOT);
                if (lbl.contains("4k")) v.has4K = true;
                if (lbl.contains("hdr")) v.hasHDR = true;
                if (lbl.contains("hd")) v.hasHD = true;
                if (lbl.equals("cc") || lbl.contains("subtitles")) v.hasCC = true;
                if (lbl.contains("creative commons")) v.isCreativeCommons = true;
                if (lbl.contains("360")) v.is360 = true;
                if (lbl.contains("live") || style.contains("live")) {
                    v.isLive = true;
                    v.kind = "live";
                }
                if (lbl.contains("members only") || style.contains("members")) v.isMembersOnly = true;
            }
        }
        JSONArray ob = r.optJSONArray("ownerBadges");
        if (ob != null) {
            for (int i = 0; i < ob.length(); i++) {
                JSONObject b = ob.optJSONObject(i);
                if (b != null && b.toString().toLowerCase(Locale.ROOT).contains("verified")) {
                    v.verified = true;
                }
            }
        }
        if (v.thumbnailUrl.isEmpty()) {
            v.thumbnailUrl = "https://i.ytimg.com/vi/" + id + "/hqdefault.jpg";
        }
        v.dedupeLists();
        return v;
    }

    private VideoItem parseReelItem(JSONObject r) {
        if (r == null) return null;
        String id = r.optString("videoId", "");
        if (id.isEmpty()) return null;
        VideoItem v = new VideoItem();
        v.kind = "short";
        v.isShortsHeuristic = true;
        v.isVertical = true;
        v.id = id;
        v.title = getRunText(r.optJSONObject("headline"));
        v.viewText = getRunText(r.optJSONObject("viewCountText"));
        v.viewCount = parseHumanFromPhrase(v.viewText);
        v.url = "https://www.youtube.com/shorts/" + id;
        v.thumbnailUrl = "https://i.ytimg.com/vi/" + id + "/hqdefault.jpg";
        return v;
    }

    private VideoItem parseShortsLockup(JSONObject s) {
        if (s == null) return null;
        String id = "";
        JSONObject tap = s.optJSONObject("onTap");
        if (tap != null) {
            JSONObject ic = tap.optJSONObject("innertubeCommand");
            if (ic != null) {
                JSONObject rw = ic.optJSONObject("reelWatchEndpoint");
                if (rw != null) id = rw.optString("videoId", "");
            }
        }
        if (id.isEmpty()) return null;
        VideoItem v = new VideoItem();
        v.kind = "short";
        v.isShortsHeuristic = true;
        v.isVertical = true;
        v.id = id;
        v.url = "https://www.youtube.com/shorts/" + id;
        JSONObject ov = s.optJSONObject("overlayMetadata");
        if (ov != null) {
            JSONObject p = ov.optJSONObject("primaryText");
            JSONObject sec = ov.optJSONObject("secondaryText");
            if (p != null) v.title = p.optString("content", "");
            if (sec != null) {
                v.viewText = sec.optString("content", "");
                v.viewCount = parseHumanFromPhrase(v.viewText);
            }
        }
        v.thumbnailUrl = "https://i.ytimg.com/vi/" + id + "/hqdefault.jpg";
        Matcher thm = HASH_PATTERN.matcher(v.title);
        while (thm.find()) v.addHashtag(thm.group(1));
        return v;
    }

    private VideoItem parsePlaylistRenderer(JSONObject p) {
        if (p == null) return null;
        String id = p.optString("playlistId", "");
        if (id.isEmpty()) return null;
        VideoItem v = new VideoItem();
        v.kind = "playlist";
        v.id = id;
        v.title = getRunText(p.optJSONObject("title"));
        v.channelName = getRunText(p.optJSONObject("shortBylineText"));
        v.durationText = p.optString("videoCount", "") + " vids";
        v.url = "https://www.youtube.com/playlist?list=" + id;
        JSONArray thumbs = p.optJSONArray("thumbnails");
        if (thumbs != null && thumbs.length() > 0) {
            JSONObject t0 = thumbs.optJSONObject(0);
            JSONArray inner = t0 != null ? t0.optJSONArray("thumbnails") : null;
            if (inner != null && inner.length() > 0) {
                v.thumbnailUrl = inner.optJSONObject(inner.length() - 1).optString("url", "");
            }
        }
        return v;
    }

    private VideoItem parseChannelRenderer(JSONObject c) {
        if (c == null) return null;
        String id = c.optString("channelId", "");
        if (id.isEmpty()) return null;
        VideoItem v = new VideoItem();
        v.kind = "channel";
        v.id = id;
        v.channelId = id;
        v.title = getRunText(c.optJSONObject("title"));
        v.channelName = v.title;
        v.descriptionSnippet = getRunText(c.optJSONObject("descriptionSnippet"));
        v.subscriberCount = parseHumanFromPhrase(getRunText(c.optJSONObject("subscriberCountText")));
        v.url = "https://www.youtube.com/channel/" + id;
        JSONObject th = c.optJSONObject("thumbnail");
        if (th != null) {
            JSONArray arr = th.optJSONArray("thumbnails");
            if (arr != null && arr.length() > 0) {
                String u = arr.optJSONObject(arr.length() - 1).optString("url", "");
                if (u.startsWith("//")) u = "https:" + u;
                v.thumbnailUrl = u;
            }
        }
        return v;
    }

    private static JSONObject buildWebContext(String hl, String gl, String visitorData) throws Exception {
        JSONObject ctx = new JSONObject();
        JSONObject client = new JSONObject();
        client.put("clientName", "WEB");
        client.put("clientVersion", "2.20261201.00.00");
        client.put("hl", hl);
        client.put("gl", gl);
        if (visitorData != null && !visitorData.isEmpty()) client.put("visitorData", visitorData);
        ctx.put("client", client);
        return ctx;
    }

    private static JSONObject buildWebContext(String hl, String gl) throws Exception {
        return buildWebContext(hl, gl, null);
    }

    private static JSONObject buildAndroidContext(String hl, String gl, String visitorData) throws Exception {
        JSONObject ctx = new JSONObject();
        JSONObject client = new JSONObject();
        client.put("clientName", "ANDROID");
        client.put("clientVersion", "20.40.45");
        client.put("androidSdkVersion", 29);
        client.put("hl", hl);
        client.put("gl", gl);
        if (visitorData != null && !visitorData.isEmpty()) client.put("visitorData", visitorData);
        ctx.put("client", client);
        return ctx;
    }

    private static String readWebCookiesSafe() {
        try {
            String c = android.webkit.CookieManager.getInstance().getCookie("https://www.youtube.com");
            return c != null ? c : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String httpPostJson(String urlStr, String jsonBody, String hl, String gl) throws Exception {
        return httpPostJson(urlStr, jsonBody, hl, gl, "WEB", null, "");
    }

    private static String httpPostJson(String urlStr, String jsonBody, String hl, String gl,
                                       String clientName, String visitorData, String cookies) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        boolean isAndroid = "ANDROID".equals(clientName);
        conn.setRequestProperty("User-Agent", isAndroid
                ? "com.google.android.youtube/20.40.45 (Linux; U; Android 10) gzip"
                : USER_AGENT);
        conn.setRequestProperty("Accept-Encoding", "gzip");
        conn.setRequestProperty("Accept-Language", hl + "-" + gl + "," + hl + ";q=0.9,en;q=0.8");
        conn.setRequestProperty("Origin", "https://www.youtube.com");
        conn.setRequestProperty("Referer", "https://www.youtube.com/");
        conn.setRequestProperty("X-YouTube-Client-Name", isAndroid ? "3" : "1");
        conn.setRequestProperty("X-YouTube-Client-Version", isAndroid ? "20.40.45" : "2.20261201.00.00");
        if (visitorData != null && !visitorData.isEmpty()) {
            conn.setRequestProperty("X-Goog-Visitor-Id", visitorData);
        }
        if (cookies != null && !cookies.isEmpty()) {
            conn.setRequestProperty("Cookie", cookies);
        }
        try (OutputStream os = conn.getOutputStream()) {
            os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
        }
        return readStream(conn);
    }

    private static String httpGet(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(12000);
        conn.setRequestProperty("User-Agent", USER_AGENT);
        conn.setRequestProperty("Accept-Encoding", "gzip");
        return readStream(conn);
    }

    private static String readStream(HttpURLConnection conn) throws Exception {
        InputStream raw = conn.getResponseCode() >= 400 ? conn.getErrorStream() : conn.getInputStream();
        if (raw == null) return "";
        if ("gzip".equalsIgnoreCase(conn.getContentEncoding())) raw = new GZIPInputStream(raw);
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(raw, StandardCharsets.UTF_8))) {
            char[] buf = new char[8192];
            int n;
            while ((n = br.read(buf)) >= 0) sb.append(buf, 0, n);
        }
        return sb.toString();
    }

    private static String getRunText(JSONObject obj) {
        if (obj == null) return "";
        String simple = obj.optString("simpleText", "");
        if (!simple.isEmpty()) return simple;
        String content = obj.optString("content", "");
        if (!content.isEmpty()) return content;
        JSONArray runs = obj.optJSONArray("runs");
        if (runs == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < runs.length(); i++) {
            JSONObject r = runs.optJSONObject(i);
            if (r != null) sb.append(r.optString("text", ""));
        }
        return sb.toString();
    }

    private static long parseHumanFromPhrase(String s) {
        if (s == null || s.isEmpty()) return -1;
        String clean = s.replace(",", "").trim();
        Matcher m = Pattern.compile("(\\d+(?:\\.\\d+)?\\s*[KMBkmb]?)").matcher(clean);
        if (m.find()) return QueryDslParser.parseHumanCount(m.group(1));
        return -1;
    }

    private static String unescapeHtml(String s) {
        return s.replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
                .replace("\n", " ");
    }
}
