package io.ultrafilter.yt;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.Calendar;

/**
 * Full 6-tab Material-Dark Ultra Filter Builder Dialog.
 * Exposes every Google Advanced Search field + 20+ YouTube-only power filters.
 */
public class FilterDialog {

    public interface Callback {
        void onApply(FilterSpec spec, boolean triggerNetworkSearch);
    }

    private static final int BG_DIALOG = Color.parseColor("#141414");
    private static final int BG_CARD = Color.parseColor("#1F1F1F");
    private static final int BG_INPUT = Color.parseColor("#2A2A2A");
    private static final int ACCENT = Color.parseColor("#FF3B30");
    private static final int ACCENT_BLUE = Color.parseColor("#3EA6FF");
    private static final int TXT_PRIMARY = Color.parseColor("#F1F1F1");
    private static final int TXT_MUTED = Color.parseColor("#AAAAAA");

    public static void show(Context ctx, FilterSpec initial, Store store, Callback cb) {
        final FilterSpec draft = initial.copy();

        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG_DIALOG);
        root.setPadding(dp(ctx, 12), dp(ctx, 12), dp(ctx, 12), dp(ctx, 10));

        // Header
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(ctx);
        title.setText("Ω  Ultra Search Filters");
        title.setTextColor(TXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        header.addView(title, tlp);

        TextView resetBtn = makePillBtn(ctx, "Reset", "#303030", "#EEEEEE");
        header.addView(resetBtn);
        root.addView(header);

        // Tab bar
        String[] tabNames = {"Keywords", "Date/Time", "Format", "Audience", "Shield", "Tools"};
        HorizontalScrollView tabScroll = new HorizontalScrollView(ctx);
        tabScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout tabRow = new LinearLayout(ctx);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setPadding(0, dp(ctx, 8), 0, dp(ctx, 8));
        tabScroll.addView(tabRow);
        root.addView(tabScroll);

        // Content container
        ScrollView bodyScroll = new ScrollView(ctx);
        int maxBodyH = (int) (ctx.getResources().getDisplayMetrics().heightPixels * 0.56f);
        LinearLayout.LayoutParams bslp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxBodyH);
        bodyScroll.setLayoutParams(bslp);
        FrameLayout bodyFrame = new FrameLayout(ctx);
        bodyScroll.addView(bodyFrame);
        root.addView(bodyScroll);

        // ---- Create field controls for all 6 tabs ----
        // Tab 0: Keywords & Scope
        LinearLayout t0 = makeTabPage(ctx);
        EditText etAll = addField(ctx, t0, "Compulsory words (ALL must match)", "space/comma separated", draft.allWords);
        EditText etExact = addField(ctx, t0, "Exact phrase(s) (comma/pipe separated)", "e.g. async runtime, zero copy", draft.exactPhrases);
        EditText etAny = addField(ctx, t0, "Any of these words (OR)", "e.g. tutorial, guide, walkthrough", draft.anyWords);
        EditText etExcl = addField(ctx, t0, "Exclude words (dropped everywhere)", "e.g. reaction compilation ai shorts", draft.excludeWords);
        Spinner spScope = addSpinner(ctx, t0, "Default keyword field scope",
                new String[]{"All fields (title+desc+channel+tags)", "Title only", "Description only", "Channel name only"},
                new String[]{FilterSpec.SCOPE_ANY, FilterSpec.SCOPE_TITLE, FilterSpec.SCOPE_DESC, FilterSpec.SCOPE_CHANNEL},
                draft.keywordScope);
        CheckBox cbWhole = addCheck(ctx, t0, "Whole-word matching only", draft.wholeWord);
        CheckBox cbCase = addCheck(ctx, t0, "Case-sensitive matching", draft.caseSensitive);
        EditText etRegex = addField(ctx, t0, "Java Regex pattern (power users)", "e.g. \\b(v[2-9]|202[5-6])\\b", draft.regexPattern);
        EditText etTitleMust = addField(ctx, t0, "Must be in TITLE", "e.g. benchmark, review", draft.titleMust);
        EditText etDescMust = addField(ctx, t0, "Must be in FULL DESCRIPTION (Deep Scan)", "e.g. source code, timestamps", draft.descMust);
        EditText etHashMust = addField(ctx, t0, "Must have ALL #hashtags", "e.g. #rust, #linux", draft.hashtagsMust);
        EditText etHashAny = addField(ctx, t0, "Must have ANY #hashtag", "e.g. #tutorial, #coding", draft.hashtagsAny);
        EditText etHashBlock = addField(ctx, t0, "Exclude #hashtags", "e.g. #shorts, #memes", draft.hashtagsBlock);
        EditText etSeoMust = addField(ctx, t0, "Hidden SEO Tags must contain (Deep Scan)", "videoDetails.keywords", draft.seoTagsMust);
        EditText etSeoBlock = addField(ctx, t0, "Hidden SEO Tags exclude", "e.g. prank, giveaway", draft.seoTagsBlock);
        EditText etLinksMust = addField(ctx, t0, "External LINKS required in description", "e.g. github.com, arxiv.org", draft.linksMust);
        EditText etLinksBlock = addField(ctx, t0, "External LINKS blocked", "e.g. amzn.to, bit.ly, patreon.com", draft.linksBlock);
        EditText etChapterMust = addField(ctx, t0, "Word in CHAPTER titles (+ jump button!)", "e.g. benchmark, conclusion", draft.chapterMust);
        EditText etCaptionMust = addField(ctx, t0, "Word SPOKEN in Transcript/Captions (+ jump!)", "e.g. memory leak", draft.captionMust);

        // Tab 1: Date & Time
        LinearLayout t1 = makeTabPage(ctx);
        addSectionNote(ctx, t1, "Exact Date & Clock-Time window uses ISO publishDate via Deep Scan automatically.");
        TextView tvAfter = new TextView(ctx);
        TextView tvBefore = new TextView(ctx);
        final long[] afterHolder = {draft.afterEpochMs};
        final long[] beforeHolder = {draft.beforeEpochMs};
        tvAfter.setTextColor(ACCENT_BLUE);
        tvBefore.setTextColor(ACCENT_BLUE);
        tvAfter.setText("After: " + (afterHolder[0] > 0 ? QueryDslParser.formatIsoShort(afterHolder[0]) : "Any"));
        tvBefore.setText("Before: " + (beforeHolder[0] > 0 ? QueryDslParser.formatIsoShort(beforeHolder[0]) : "Any"));

        LinearLayout afterRow = makeBtnRow(ctx);
        TextView pickAfter = makePillBtn(ctx, "Pick After Date+Time", "#2A2A2A", "#FFFFFF");
        TextView clrAfter = makePillBtn(ctx, "Clear", "#382222", "#FF8888");
        pickAfter.setOnClickListener(v -> pickDateTime(ctx, afterHolder[0], ms -> {
            afterHolder[0] = ms;
            tvAfter.setText("After: " + QueryDslParser.formatIsoShort(ms));
        }));
        clrAfter.setOnClickListener(v -> { afterHolder[0] = -1; tvAfter.setText("After: Any"); });
        afterRow.addView(pickAfter);
        afterRow.addView(space(ctx, 8));
        afterRow.addView(clrAfter);
        t1.addView(tvAfter);
        t1.addView(afterRow);

        LinearLayout beforeRow = makeBtnRow(ctx);
        TextView pickBefore = makePillBtn(ctx, "Pick Before Date+Time", "#2A2A2A", "#FFFFFF");
        TextView clrBefore = makePillBtn(ctx, "Clear", "#382222", "#FF8888");
        pickBefore.setOnClickListener(v -> pickDateTime(ctx, beforeHolder[0], ms -> {
            beforeHolder[0] = ms;
            tvBefore.setText("Before: " + QueryDslParser.formatIsoShort(ms));
        }));
        clrBefore.setOnClickListener(v -> { beforeHolder[0] = -1; tvBefore.setText("Before: Any"); });
        beforeRow.addView(pickBefore);
        beforeRow.addView(space(ctx, 8));
        beforeRow.addView(clrBefore);
        t1.addView(tvBefore);
        t1.addView(beforeRow);

        EditText etLast = addField(ctx, t1, "Quick Interval (supports 30m, 6h, 7d, 30d, 2w, 3mo, 1y)", "e.g. 7d, 30d, 6h, 90m (or raw minutes)",
                draft.lastMinutes > 0 ? QueryDslParser.formatAgeMinutes(draft.lastMinutes) : "");
        // Full text input so users can type 7d, 30d, 6h, 2w, 1mo, 1y (not digits-only!)
        LinearLayout qInt = makeBtnRow(ctx);
        String[] qLbls = {"1h", "6h", "24h", "3d", "7d", "14d", "30d", "90d", "1y"};
        for (int i = 0; i < qLbls.length; i++) {
            final String lbl = qLbls[i];
            TextView b = makePillBtn(ctx, lbl, "#262626", "#DDDDDD");
            b.setOnClickListener(v -> etLast.setText(lbl));
            qInt.addView(b);
            qInt.addView(space(ctx, 4));
        }
        HorizontalScrollView qIntScroll = new HorizontalScrollView(ctx);
        qIntScroll.setHorizontalScrollBarEnabled(false);
        qIntScroll.addView(qInt);
        t1.addView(qIntScroll);

        EditText etMinAge = addField(ctx, t1, "Minimum Age (skip brand-new: e.g. 24h, 3d, 2w)", "blank = off",
                draft.minAgeMinutes > 0 ? QueryDslParser.formatAgeMinutes(draft.minAgeMinutes) : "");

        EditText etTod = addField(ctx, t1, "Time-of-day publish window (local HH:mm-HH:mm)", "e.g. 09:00-18:00 or 22:00-06:00",
                (draft.todStartMin >= 0 && draft.todEndMin >= 0)
                        ? String.format("%02d:%02d-%02d:%02d", draft.todStartMin / 60, draft.todStartMin % 60, draft.todEndMin / 60, draft.todEndMin % 60)
                        : "");
        Spinner spDays = addSpinner(ctx, t1, "Day of week filter",
                new String[]{"All days", "Weekdays only (Mon–Fri)", "Weekends only (Sat–Sun)"},
                new String[]{FilterSpec.DAYS_ALL, FilterSpec.DAYS_WEEKDAY, FilterSpec.DAYS_WEEKEND},
                draft.daysFilter);

        // Tab 2: Format & Quality
        LinearLayout t2 = makeTabPage(ctx);
        Spinner spType = addSpinner(ctx, t2, "Strict Content Mode",
                new String[]{
                        "All types",
                        "Videos Only (NO Shorts!)",
                        "Shorts Only",
                        "Live Now Only",
                        "Upcoming / Premieres",
                        "No Lives & No Premieres",
                        "Playlists Only",
                        "Channels Only"
                },
                new String[]{
                        FilterSpec.TYPE_ALL, FilterSpec.TYPE_VIDEO, FilterSpec.TYPE_SHORT,
                        FilterSpec.TYPE_LIVE, FilterSpec.TYPE_UPCOMING, FilterSpec.TYPE_NO_LIVE,
                        FilterSpec.TYPE_PLAYLIST, FilterSpec.TYPE_CHANNEL
                },
                draft.contentType);
        CheckBox cbStrictShorts = addCheck(ctx, t2, "Strict Shorts blocker (also drops vertical ≤180s & #shorts)", draft.strictShortsCheck);
        EditText etMinDur = addField(ctx, t2, "Min duration (e.g. 90s, 8m, 1h15m)", "blank = no min",
                draft.minDurationSec >= 0 ? VideoItem.formatDuration(draft.minDurationSec) : "");
        EditText etMaxDur = addField(ctx, t2, "Max duration (e.g. 60s, 20m, 2h)", "blank = no max",
                draft.maxDurationSec >= 0 ? VideoItem.formatDuration(draft.maxDurationSec) : "");
        LinearLayout durQ = makeBtnRow(ctx);
        String[][] dP = {{"<1m", "", "60"}, {"1-4m", "60", "240"}, {"4-20m", "240", "1200"}, {"20-60m", "1200", "3600"}, {">1h", "3600", ""}};
        for (String[] dp : dP) {
            TextView b = makePillBtn(ctx, dp[0], "#262626", "#DDDDDD");
            b.setOnClickListener(v -> { etMinDur.setText(dp[1].isEmpty() ? "" : dp[1] + "s"); etMaxDur.setText(dp[2].isEmpty() ? "" : dp[2] + "s"); });
            durQ.addView(b);
            durQ.addView(space(ctx, 4));
        }
        t2.addView(durQ);

        CheckBox cb4K = addCheck(ctx, t2, "4K Ultra HD only", draft.feat4K);
        CheckBox cbHD = addCheck(ctx, t2, "HD (720p+) only", draft.featHD);
        CheckBox cbHDR = addCheck(ctx, t2, "HDR only", draft.featHDR);
        CheckBox cbSubCC = addCheck(ctx, t2, "Has Subtitles / CC", draft.featCC);
        CheckBox cbLicense = addCheck(ctx, t2, "Creative Commons (reusable license)", draft.featCreativeCommons);
        CheckBox cb360 = addCheck(ctx, t2, "360° video", draft.feat360);
        CheckBox cbVR = addCheck(ctx, t2, "VR180", draft.featVR180);
        CheckBox cb3D = addCheck(ctx, t2, "3D", draft.feat3D);
        CheckBox cbLoc = addCheck(ctx, t2, "With Location tag", draft.featLocation);
        EditText etCategory = addField(ctx, t2, "Category filter (Deep Scan)", "e.g. Education, Science & Technology, Gaming, Music", draft.categoryFilter);

        // Tab 3: Audience, Channel & Language
        LinearLayout t3 = makeTabPage(ctx);
        EditText etMinViews = addField(ctx, t3, "Min views (supports K/M/B)", "e.g. 5k, 100k, 1m",
                draft.minViews >= 0 ? VideoItem.formatCount(draft.minViews) : "");
        EditText etMaxViews = addField(ctx, t3, "Max views (find hidden gems!)", "e.g. 50k, 250k",
                draft.maxViews >= 0 ? VideoItem.formatCount(draft.maxViews) : "");
        EditText etVel = addField(ctx, t3, "Min Viral Velocity (views per hour)", "e.g. 200",
                draft.minViewsPerHour >= 0 ? String.valueOf((long) draft.minViewsPerHour) : "");
        EditText etMinSubs = addField(ctx, t3, "Min channel subscribers (Subs scan)", "e.g. 1k",
                draft.minSubs >= 0 ? VideoItem.formatCount(draft.minSubs) : "");
        EditText etMaxSubs = addField(ctx, t3, "Max channel subscribers (small creators!)", "e.g. 50k",
                draft.maxSubs >= 0 ? VideoItem.formatCount(draft.maxSubs) : "");
        EditText etOutlier = addField(ctx, t3, "Min Outlier Score (views ÷ subs ratio)", "e.g. 3.0 = 3x channel size!",
                draft.minOutlier >= 0 ? String.valueOf(draft.minOutlier) : "");
        EditText etChAllow = addField(ctx, t3, "Channel Allowlist (site: equivalent)", "comma-separated names, @handles, or UC IDs", draft.channelAllow);
        EditText etChBlock = addField(ctx, t3, "Channel Blocklist (this search only)", "comma-separated names / @handles", draft.channelBlock);
        EditText etChMust = addField(ctx, t3, "Channel name must contain", "e.g. official, labs", draft.channelMust);
        EditText etGl = addField(ctx, t3, "Country / Region override (gl)", "e.g. US, IN, GB, JP, DE", draft.regionGl);
        EditText etHl = addField(ctx, t3, "Language code override (hl)", "e.g. en, hi, ja, es", draft.langHl);
        Spinner spScript = addSpinner(ctx, t3, "Title Script filter (block auto-translated/foreign)",
                new String[]{"Any script", "Latin / English", "Devanagari / Hindi", "CJK (Chinese/Japanese/Korean)", "Cyrillic", "Arabic", "Exclude CJK"},
                new String[]{FilterSpec.SCRIPT_ANY, FilterSpec.SCRIPT_LATIN, FilterSpec.SCRIPT_DEVANAGARI,
                        FilterSpec.SCRIPT_CJK, FilterSpec.SCRIPT_CYRILLIC, FilterSpec.SCRIPT_ARABIC, FilterSpec.SCRIPT_NO_CJK},
                draft.scriptFilter);

        // Tab 4: Anti-Noise & Engine
        LinearLayout t4 = makeTabPage(ctx);
        Spinner spSort = addSpinner(ctx, t4, "Sort results across ALL scanned pages by",
                new String[]{"YouTube Relevance", "Newest (exact timestamp)", "Oldest First", "Most Views",
                        "Least Views", "Shortest First", "Longest First", "Viral Velocity (views/hr)",
                        "Outlier Score (views/subs)", "Ultra Keyword Match Score"},
                new String[]{FilterSpec.SORT_RELEVANCE, FilterSpec.SORT_NEWEST, FilterSpec.SORT_OLDEST,
                        FilterSpec.SORT_VIEWS_DESC, FilterSpec.SORT_VIEWS_ASC, FilterSpec.SORT_DURATION_ASC,
                        FilterSpec.SORT_DURATION_DESC, FilterSpec.SORT_VELOCITY, FilterSpec.SORT_OUTLIER,
                        FilterSpec.SORT_SCORE},
                draft.sortBy);
        EditText etPages = addField(ctx, t4, "Auto-Pagination pages to scan (1–10)", "More pages = deeper strict matches", String.valueOf(draft.maxPages));
        etPages.setInputType(InputType.TYPE_CLASS_NUMBER);
        EditText etCaps = addField(ctx, t4, "Max ALL-CAPS % in title (100 = off)", "e.g. 45 drops shouting clickbait", String.valueOf(draft.maxCapsPercent));
        etCaps.setInputType(InputType.TYPE_CLASS_NUMBER);
        EditText etEmoji = addField(ctx, t4, "Max emojis in title (blank = off)", "e.g. 2",
                draft.maxEmojis >= 0 ? String.valueOf(draft.maxEmojis) : "");
        etEmoji.setInputType(InputType.TYPE_CLASS_NUMBER);
        CheckBox cbClickbait = addCheck(ctx, t4, "Anti-Clickbait phrase shield", draft.hideClickbait);
        CheckBox cbWatched = addCheck(ctx, t4, "Hide already-opened videos", draft.hideWatched);
        CheckBox cbMembers = addCheck(ctx, t4, "Hide Members-Only videos", draft.hideMembersOnly);
        CheckBox cbMixes = addCheck(ctx, t4, "Hide Mix auto-playlists", draft.hideMixes);
        CheckBox cbDeep = addCheck(ctx, t4, "Force Deep Scan (full desc, exact time, SEO tags, chapters)", draft.deepScan);
        CheckBox cbCapsScan = addCheck(ctx, t4, "Force Caption/Transcript Scan", draft.scanCaptions);
        CheckBox cbSubsScan = addCheck(ctx, t4, "Force Channel Subscriber Scan (for outlier/subs)", draft.scanSubs);
        CheckBox cbHints = addCheck(ctx, t4, "Send closest server-side `sp` Protobuf hints", draft.useServerHints);
        CheckBox cbCookies = addCheck(ctx, t4, "Use YouTube Web session cookies (deeper hard-query results)", draft.useWebCookies);

        // Tab 5: Tools & Presets
        LinearLayout t5 = makeTabPage(ctx);
        EditText etPresetName = addField(ctx, t5, "Save current filters as a custom Lens", "e.g. Rust Deep Dives", draft.presetName);
        TextView saveLensBtn = makePillBtn(ctx, "Save Custom Lens", "#1D4E89", "#FFFFFF");
        t5.addView(saveLensBtn);
        t5.addView(space(ctx, 10));

        TextView copyDslBtn = makePillBtn(ctx, "Copy Google-Style DSL Query", "#2A2A2A", "#FFFFFF");
        TextView exportJsonBtn = makePillBtn(ctx, "Copy JSON Recipe to Clipboard", "#2A2A2A", "#FFFFFF");
        TextView importJsonBtn = makePillBtn(ctx, "Import JSON Recipe from Clipboard", "#2A2A2A", "#3EA6FF");
        t5.addView(copyDslBtn);
        t5.addView(space(ctx, 6));
        t5.addView(exportJsonBtn);
        t5.addView(space(ctx, 6));
        t5.addView(importJsonBtn);
        t5.addView(space(ctx, 12));

        addSectionNote(ctx, t5, "DSL Cheat Sheet:\n"
                + "\"exact phrase\"  -exclude  #hashtag  -#tag\n"
                + "title:  desc:  tag:  -tag:  link:  -link:\n"
                + "chapter:  caption:  channel:  -channel:\n"
                + "regex:  after:2025-01-01T09:00  before:\n"
                + "last:6h  minage:3d  tod:09:00-18:00  days:weekend\n"
                + "dur:10m-40m  views:1k-50k  vel:>200/h\n"
                + "subs:<50k  outlier:>3  type:video|short|live\n"
                + "4k:1  hd:1  hdr:1  cc:1  subs_cc:1  gl:IN  hl:en\n"
                + "script:latin|devanagari|cjk  caps:<45  emoji:<2\n"
                + "sort:newest|oldest|views|least|vel|outlier|score  pages:5");

        LinearLayout[] pages = {t0, t1, t2, t3, t4, t5};
        TextView[] tabBtns = new TextView[tabNames.length];
        for (int i = 0; i < pages.length; i++) {
            pages[i].setVisibility(i == 0 ? View.VISIBLE : View.GONE);
            bodyFrame.addView(pages[i]);
            final int idx = i;
            TextView tb = makePillBtn(ctx, tabNames[i], i == 0 ? "#FF3B30" : "#262626", "#FFFFFF");
            tb.setOnClickListener(v -> {
                for (int j = 0; j < pages.length; j++) {
                    pages[j].setVisibility(j == idx ? View.VISIBLE : View.GONE);
                    stylePill(ctx, tabBtns[j], j == idx ? "#FF3B30" : "#262626", "#FFFFFF");
                }
                bodyScroll.scrollTo(0, 0);
            });
            tabBtns[i] = tb;
            tabRow.addView(tb);
            tabRow.addView(space(ctx, 6));
        }

        // Bottom actions
        LinearLayout bottom = new LinearLayout(ctx);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setPadding(0, dp(ctx, 10), 0, 0);
        TextView btnCancel = makePillBtn(ctx, "Cancel", "#2A2A2A", "#CCCCCC");
        TextView btnRefilter = makePillBtn(ctx, "Re-Filter Cached", "#1E3A5F", "#82CFFF");
        TextView btnApply = makePillBtn(ctx, "Apply & Search", "#FF3B30", "#FFFFFF");
        bottom.addView(btnCancel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f));
        bottom.addView(space(ctx, 6));
        bottom.addView(btnRefilter, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f));
        bottom.addView(space(ctx, 6));
        bottom.addView(btnApply, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f));
        root.addView(bottom);

        AlertDialog dlg = new AlertDialog.Builder(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setView(root)
                .create();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(roundRect(ctx, BG_DIALOG, 16, "#333333", 1));
        }

        Runnable readIntoDraft = () -> {
            draft.allWords = txt(etAll);
            draft.exactPhrases = txt(etExact);
            draft.anyWords = txt(etAny);
            draft.excludeWords = txt(etExcl);
            draft.keywordScope = selVal(spScope);
            draft.wholeWord = cbWhole.isChecked();
            draft.caseSensitive = cbCase.isChecked();
            draft.regexPattern = txt(etRegex);
            draft.titleMust = txt(etTitleMust);
            draft.descMust = txt(etDescMust);
            draft.hashtagsMust = txt(etHashMust);
            draft.hashtagsAny = txt(etHashAny);
            draft.hashtagsBlock = txt(etHashBlock);
            draft.seoTagsMust = txt(etSeoMust);
            draft.seoTagsBlock = txt(etSeoBlock);
            draft.linksMust = txt(etLinksMust);
            draft.linksBlock = txt(etLinksBlock);
            draft.chapterMust = txt(etChapterMust);
            draft.captionMust = txt(etCaptionMust);

            draft.afterEpochMs = afterHolder[0];
            draft.beforeEpochMs = beforeHolder[0];
            draft.lastMinutes = QueryDslParser.parseAgeMinutes(txt(etLast));
            draft.minAgeMinutes = QueryDslParser.parseAgeMinutes(txt(etMinAge));
            String tod = txt(etTod);
            if (tod.contains("-")) {
                String[] tp = tod.split("-");
                draft.todStartMin = parseTodMin(tp[0]);
                draft.todEndMin = parseTodMin(tp[1]);
            } else {
                draft.todStartMin = -1;
                draft.todEndMin = -1;
            }
            draft.daysFilter = selVal(spDays);

            draft.contentType = selVal(spType);
            draft.strictShortsCheck = cbStrictShorts.isChecked();
            draft.minDurationSec = (int) QueryDslParser.parseDurationSeconds(txt(etMinDur));
            draft.maxDurationSec = (int) QueryDslParser.parseDurationSeconds(txt(etMaxDur));
            draft.feat4K = cb4K.isChecked();
            draft.featHD = cbHD.isChecked();
            draft.featHDR = cbHDR.isChecked();
            draft.featCC = cbSubCC.isChecked();
            draft.featCreativeCommons = cbLicense.isChecked();
            draft.feat360 = cb360.isChecked();
            draft.featVR180 = cbVR.isChecked();
            draft.feat3D = cb3D.isChecked();
            draft.featLocation = cbLoc.isChecked();
            draft.categoryFilter = txt(etCategory);

            draft.minViews = QueryDslParser.parseHumanCount(txt(etMinViews));
            draft.maxViews = QueryDslParser.parseHumanCount(txt(etMaxViews));
            draft.minViewsPerHour = txt(etVel).isEmpty() ? -1 : parseDoubleSafe(txt(etVel), -1);
            draft.minSubs = QueryDslParser.parseHumanCount(txt(etMinSubs));
            draft.maxSubs = QueryDslParser.parseHumanCount(txt(etMaxSubs));
            draft.minOutlier = txt(etOutlier).isEmpty() ? -1 : parseDoubleSafe(txt(etOutlier), -1);
            draft.channelAllow = txt(etChAllow);
            draft.channelBlock = txt(etChBlock);
            draft.channelMust = txt(etChMust);
            draft.regionGl = txt(etGl).toUpperCase();
            draft.langHl = txt(etHl);
            draft.scriptFilter = selVal(spScript);

            draft.sortBy = selVal(spSort);
            draft.maxPages = Math.max(1, Math.min(10, parseIntSafe(txt(etPages), 3)));
            draft.maxCapsPercent = Math.max(0, Math.min(100, parseIntSafe(txt(etCaps), 100)));
            draft.maxEmojis = txt(etEmoji).isEmpty() ? -1 : parseIntSafe(txt(etEmoji), -1);
            draft.hideClickbait = cbClickbait.isChecked();
            draft.hideWatched = cbWatched.isChecked();
            draft.hideMembersOnly = cbMembers.isChecked();
            draft.hideMixes = cbMixes.isChecked();
            draft.deepScan = cbDeep.isChecked();
            draft.scanCaptions = cbCapsScan.isChecked();
            draft.scanSubs = cbSubsScan.isChecked();
            draft.useServerHints = cbHints.isChecked();
            draft.useWebCookies = cbCookies.isChecked();
            draft.presetName = txt(etPresetName);
        };

        resetBtn.setOnClickListener(v -> {
            FilterSpec fresh = new FilterSpec();
            fresh.query = initial.query;
            dlg.dismiss();
            show(ctx, fresh, store, cb);
        });
        btnCancel.setOnClickListener(v -> dlg.dismiss());
        btnRefilter.setOnClickListener(v -> {
            readIntoDraft.run();
            dlg.dismiss();
            cb.onApply(draft, false);
        });
        btnApply.setOnClickListener(v -> {
            readIntoDraft.run();
            dlg.dismiss();
            cb.onApply(draft, true);
        });
        saveLensBtn.setOnClickListener(v -> {
            readIntoDraft.run();
            if (draft.presetName.isEmpty()) {
                Toast.makeText(ctx, "Enter a Lens name first", Toast.LENGTH_SHORT).show();
                return;
            }
            store.saveCustomPreset(draft);
            Toast.makeText(ctx, "Saved Lens: " + draft.presetName, Toast.LENGTH_SHORT).show();
        });
        copyDslBtn.setOnClickListener(v -> {
            readIntoDraft.run();
            copy(ctx, "YT UltraFilter DSL", QueryDslParser.toDsl(draft));
        });
        exportJsonBtn.setOnClickListener(v -> {
            readIntoDraft.run();
            copy(ctx, "YT UltraFilter JSON", draft.toJson().toString());
        });
        importJsonBtn.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence cs = cm.getPrimaryClip().getItemAt(0).getText();
                if (cs != null) {
                    try {
                        FilterSpec imp = FilterSpec.fromJson(new JSONObject(cs.toString()));
                        dlg.dismiss();
                        show(ctx, imp, store, cb);
                        Toast.makeText(ctx, "Imported JSON recipe!", Toast.LENGTH_SHORT).show();
                        return;
                    } catch (Exception e) {
                        Toast.makeText(ctx, "Invalid JSON in clipboard", Toast.LENGTH_SHORT).show();
                    }
                }
            } else {
                Toast.makeText(ctx, "Clipboard empty", Toast.LENGTH_SHORT).show();
            }
        });

        dlg.show();
    }

    // ---- Helper UI builders ----

    private interface LongCb { void onPicked(long ms); }

    private static void pickDateTime(Context ctx, long initialMs, LongCb cb) {
        Calendar cal = Calendar.getInstance();
        if (initialMs > 0) cal.setTimeInMillis(initialMs);
        new DatePickerDialog(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert, (dp, y, m, d) -> {
            new TimePickerDialog(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert, (tp, h, min) -> {
                Calendar out = Calendar.getInstance();
                out.set(y, m, d, h, min, 0);
                out.set(Calendar.MILLISECOND, 0);
                cb.onPicked(out.getTimeInMillis());
            }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show();
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show();
    }

    private static LinearLayout makeTabPage(Context ctx) {
        LinearLayout ll = new LinearLayout(ctx);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setPadding(dp(ctx, 2), dp(ctx, 4), dp(ctx, 2), dp(ctx, 12));
        return ll;
    }

    private static EditText addField(Context ctx, LinearLayout parent, String label, String hint, String value) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(TXT_MUTED);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setPadding(dp(ctx, 2), dp(ctx, 8), 0, dp(ctx, 3));
        parent.addView(tv);

        EditText et = new EditText(ctx);
        et.setText(value != null ? value : "");
        et.setHint(hint);
        et.setHintTextColor(Color.parseColor("#6E6E6E"));
        et.setTextColor(TXT_PRIMARY);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        et.setSingleLine(true);
        et.setBackground(roundRect(ctx, BG_INPUT, 8, "#3B3B3B", 1));
        et.setPadding(dp(ctx, 10), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8));
        parent.addView(et);
        return et;
    }

    private static Spinner addSpinner(Context ctx, LinearLayout parent, String label,
                                      String[] labels, String[] values, String selected) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(TXT_MUTED);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setPadding(dp(ctx, 2), dp(ctx, 8), 0, dp(ctx, 3));
        parent.addView(tv);

        Spinner sp = new Spinner(ctx);
        ArrayAdapter<String> ad = new ArrayAdapter<String>(ctx, android.R.layout.simple_spinner_dropdown_item, labels) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View v = super.getView(position, convertView, parent);
                if (v instanceof TextView) ((TextView) v).setTextColor(TXT_PRIMARY);
                return v;
            }
            @Override
            public View getDropDownView(int position, View convertView, ViewGroup parent) {
                View v = super.getDropDownView(position, convertView, parent);
                v.setBackgroundColor(BG_INPUT);
                if (v instanceof TextView) ((TextView) v).setTextColor(TXT_PRIMARY);
                return v;
            }
        };
        sp.setAdapter(ad);
        sp.setBackground(roundRect(ctx, BG_INPUT, 8, "#3B3B3B", 1));
        sp.setTag(values);
        int idx = 0;
        for (int i = 0; i < values.length; i++) if (values[i].equals(selected)) idx = i;
        sp.setSelection(idx);
        parent.addView(sp);
        return sp;
    }

    private static CheckBox addCheck(Context ctx, LinearLayout parent, String label, boolean checked) {
        CheckBox cb = new CheckBox(ctx);
        cb.setText(label);
        cb.setChecked(checked);
        cb.setTextColor(TXT_PRIMARY);
        cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        cb.setPadding(dp(ctx, 4), dp(ctx, 4), dp(ctx, 4), dp(ctx, 4));
        parent.addView(cb);
        return cb;
    }

    private static void addSectionNote(Context ctx, LinearLayout parent, String note) {
        TextView tv = new TextView(ctx);
        tv.setText(note);
        tv.setTextColor(Color.parseColor("#B5B5B5"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setBackground(roundRect(ctx, BG_CARD, 8, "#333333", 1));
        tv.setPadding(dp(ctx, 10), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8));
        parent.addView(tv);
    }

    private static LinearLayout makeBtnRow(Context ctx) {
        LinearLayout ll = new LinearLayout(ctx);
        ll.setOrientation(LinearLayout.HORIZONTAL);
        ll.setPadding(0, dp(ctx, 5), 0, dp(ctx, 6));
        return ll;
    }

    private static TextView makePillBtn(Context ctx, String text, String bgHex, String fgHex) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        stylePill(ctx, tv, bgHex, fgHex);
        return tv;
    }

    private static void stylePill(Context ctx, TextView tv, String bgHex, String fgHex) {
        tv.setTextColor(Color.parseColor(fgHex));
        tv.setBackground(roundRect(ctx, Color.parseColor(bgHex), 18, "#444444", 0.5f));
        tv.setPadding(dp(ctx, 12), dp(ctx, 7), dp(ctx, 12), dp(ctx, 7));
    }

    private static View space(Context ctx, int dpW) {
        View v = new View(ctx);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(ctx, dpW), dp(ctx, dpW)));
        return v;
    }

    private static GradientDrawable roundRect(Context ctx, int fill, float rDp, String strokeHex, float strokeDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(ctx, rDp));
        if (strokeDp > 0) g.setStroke(Math.max(1, dp(ctx, strokeDp)), Color.parseColor(strokeHex));
        return g;
    }

    private static String txt(EditText et) { return et.getText().toString().trim(); }
    private static String selVal(Spinner sp) {
        String[] vals = (String[]) sp.getTag();
        int i = sp.getSelectedItemPosition();
        return (vals != null && i >= 0 && i < vals.length) ? vals[i] : "";
    }
    private static int parseIntSafe(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }
    private static double parseDoubleSafe(String s, double def) {
        try { return Double.parseDouble(s.trim()); } catch (Exception e) { return def; }
    }
    private static int parseTodMin(String s) {
        try {
            String[] p = s.trim().split(":");
            return Integer.parseInt(p[0]) * 60 + (p.length > 1 ? Integer.parseInt(p[1]) : 0);
        } catch (Exception e) { return -1; }
    }
    private static void copy(Context ctx, String label, String val) {
        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, val));
        Toast.makeText(ctx, "Copied " + label, Toast.LENGTH_SHORT).show();
    }
    private static int dp(Context ctx, float dp) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, ctx.getResources().getDisplayMetrics());
    }
}
