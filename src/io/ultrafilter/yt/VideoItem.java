package io.ultrafilter.yt;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Rich YouTube search result item supporting videos, Shorts, live streams,
 * upcoming premieres, playlists, channels, plus Deep Scan enrichment.
 */
public class VideoItem {
    public String kind = "video"; // video | short | live | upcoming | playlist | channel
    public String id = "";        // videoId, playlistId, or channelId
    public String title = "";
    public String url = "";
    public String thumbnailUrl = "";

    public String channelName = "";
    public String channelId = "";
    public String channelHandle = "";
    public String channelAvatarUrl = "";
    public long subscriberCount = -1L;
    public boolean verified = false;

    public String descriptionSnippet = "";
    public String fullDescription = "";
    public boolean deepScanned = false;
    public boolean captionsScanned = false;
    public boolean subsScanned = false;

    public long durationSec = -1L;
    public String durationText = "";
    public long viewCount = -1L;
    public String viewText = "";
    public String publishedText = "";
    public String publishDateIso = "";   // exact ISO-8601 from player microformat
    public long publishEpochMs = -1L;    // exact or estimated epoch ms
    public boolean exactTimestamp = false;

    public int thumbWidth = 0;
    public int thumbHeight = 0;
    public int videoWidth = 0;
    public int videoHeight = 0;
    public boolean isVertical = false;
    public boolean isShortsHeuristic = false;
    public boolean isMembersOnly = false;
    public boolean isMix = false;
    public boolean isLive = false;
    public boolean isUpcoming = false;
    public boolean isUnplayable = false;
    public boolean has4K = false;
    public boolean hasHD = false;
    public boolean hasHDR = false;
    public boolean hasCC = false;
    public boolean isCreativeCommons = false;
    public boolean is360 = false;
    public String category = "";
    public String captionTrackUrl = "";
    public String captionLanguage = "";

    public List<String> hashtags = new ArrayList<>();
    public List<String> seoTags = new ArrayList<>();
    public List<String> externalLinks = new ArrayList<>();
    public List<Chapter> chapters = new ArrayList<>();
    public List<CaptionHit> captionHits = new ArrayList<>();

    // Computed evaluation output
    public double viewsPerHour = -1.0;
    public double outlierScore = -1.0;
    public double matchScore = 0.0;
    public int allCapsPercent = 0;
    public int emojiCount = 0;
    public String detectedScript = "latin";
    public List<String> matchReasons = new ArrayList<>();
    public String highlightSnippet = "";
    public int jumpToSec = -1;

    public static class Chapter {
        public final int seconds;
        public final String title;
        public Chapter(int seconds, String title) {
            this.seconds = seconds;
            this.title = title;
        }
    }

    public static class CaptionHit {
        public final int seconds;
        public final String text;
        public CaptionHit(int seconds, String text) {
            this.seconds = seconds;
            this.text = text;
        }
    }

    public String getBestDescription() {
        return (fullDescription != null && !fullDescription.isEmpty())
                ? fullDescription : (descriptionSnippet != null ? descriptionSnippet : "");
    }

    public String getWatchUrl() {
        if ("channel".equals(kind)) {
            return channelId.isEmpty() ? url : "https://www.youtube.com/channel/" + channelId;
        }
        if ("playlist".equals(kind)) {
            return "https://www.youtube.com/playlist?list=" + id;
        }
        if ("short".equals(kind)) {
            return "https://www.youtube.com/shorts/" + id;
        }
        String u = "https://www.youtube.com/watch?v=" + id;
        if (jumpToSec > 0) u += "&t=" + jumpToSec + "s";
        return u;
    }

    public String getWatchUrlAt(int sec) {
        if ("short".equals(kind) || "playlist".equals(kind) || "channel".equals(kind)) {
            return getWatchUrl();
        }
        return "https://www.youtube.com/watch?v=" + id + "&t=" + Math.max(0, sec) + "s";
    }

    public void addHashtag(String tag) {
        if (tag == null) return;
        String clean = tag.trim().toLowerCase();
        if (clean.startsWith("#")) clean = clean.substring(1);
        if (clean.isEmpty()) return;
        String norm = "#" + clean;
        if (!hashtags.contains(norm)) hashtags.add(norm);
    }

    public void dedupeLists() {
        Set<String> hs = new LinkedHashSet<>(hashtags);
        hashtags = new ArrayList<>(hs);
        Set<String> ls = new LinkedHashSet<>(externalLinks);
        externalLinks = new ArrayList<>(ls);
        Set<String> ts = new LinkedHashSet<>(seoTags);
        seoTags = new ArrayList<>(ts);
    }

    public static String formatDuration(long sec) {
        if (sec < 0) return "";
        long h = sec / 3600;
        long m = (sec % 3600) / 60;
        long s = sec % 60;
        if (h > 0) return String.format("%d:%02d:%02d", h, m, s);
        return String.format("%d:%02d", m, s);
    }

    public static String formatCount(long n) {
        if (n < 0) return "";
        if (n >= 1_000_000_000L) return String.format("%.1fB", n / 1_000_000_000.0);
        if (n >= 1_000_000L) return String.format("%.1fM", n / 1_000_000.0);
        if (n >= 1_000L) return String.format(n >= 10_000L ? "%.0fK" : "%.1fK", n / 1_000.0);
        return String.valueOf(n);
    }
}
