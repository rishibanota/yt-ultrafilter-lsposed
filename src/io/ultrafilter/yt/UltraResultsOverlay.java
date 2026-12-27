package io.ultrafilter.yt;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Full-screen IN-PROCESS Ultra Search Results overlay Dialog.
 * Runs directly inside app.revanced.android.youtube — ZERO app switching,
 * ZERO floating pill, pure Android framework views (no R.* resource deps).
 *
 * Tapping any video closes the overlay and plays seamlessly inside ReVanced YouTube.
 */
public class UltraResultsOverlay {

    private static final int BG = Color.parseColor("#0F0F0F");
    private static final int CHIP = Color.parseColor("#272727");
    private static final int TXT = Color.parseColor("#F1F1F1");
    private static final int MUTED = Color.parseColor("#AAAAAA");

    private final Activity host;
    private final Store store;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService searchExec = Executors.newSingleThreadExecutor();
    private final ExecutorService thumbExec = Executors.newFixedThreadPool(4);
    private final AtomicBoolean cancelFlag = new AtomicBoolean(false);
    private final InnerTubeClient client = new InnerTubeClient();
    private final LruCache<String, Bitmap> thumbCache;

    private Dialog dialog;
    private FilterSpec currentSpec;
    private List<VideoItem> rawResults = new ArrayList<>();
    private List<VideoItem> displayed = new ArrayList<>();

    private EditText etSearch;
    private TextView tvFilterBadge;
    private TextView tvStatus;
    private ProgressBar progressBar;
    private LinearLayout lensRow;
    private LinearLayout activeChipRow;
    private TextView btnStop;
    private ResultAdapter adapter;

    public static void show(Activity host, FilterSpec spec, boolean autoRun) {
        if (host == null || host.isFinishing()) return;
        new UltraResultsOverlay(host, spec).open(autoRun);
    }

    private UltraResultsOverlay(Activity host, FilterSpec initial) {
        this.host = host;
        this.store = new Store(host);
        this.currentSpec = initial != null ? initial.copy() : new FilterSpec();
        int maxMemKb = (int) (Runtime.getRuntime().maxMemory() / 1024);
        this.thumbCache = new LruCache<String, Bitmap>(Math.max(3072, Math.min(16384, maxMemKb / 14))) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return value.getByteCount() / 1024;
            }
        };
    }

    private void open(boolean autoRun) {
        dialog = new Dialog(host, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(BG));
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }

        LinearLayout root = new LinearLayout(host);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        // Sleek native YouTube-style single-row toolbar (NO separate-app header!)
        LinearLayout searchBar = new LinearLayout(host);
        searchBar.setOrientation(LinearLayout.HORIZONTAL);
        searchBar.setGravity(Gravity.CENTER_VERTICAL);
        searchBar.setPadding(dp(8), dp(10), dp(8), dp(6));

        TextView btnBack = makeChip("←", "#1C1C1C", "#FFFFFF");
        btnBack.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        btnBack.setBackground(round("#1C1C1C", 18, null));
        btnBack.setOnClickListener(v -> dismissClean());
        searchBar.addView(btnBack);
        searchBar.addView(space(6));

        etSearch = new EditText(host);
        etSearch.setHint("Search YouTube (or DSL filters…)");
        etSearch.setHintTextColor(Color.parseColor("#888888"));
        etSearch.setTextColor(TXT);
        etSearch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        etSearch.setSingleLine(true);
        etSearch.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        etSearch.setBackground(round("#272727", 20, null));
        etSearch.setPadding(dp(14), dp(8), dp(12), dp(8));
        etSearch.setText(QueryDslParser.toDsl(currentSpec));
        etSearch.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                    || (ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER && ev.getAction() == KeyEvent.ACTION_DOWN)) {
                runSearch();
                return true;
            }
            return false;
        });
        searchBar.addView(etSearch, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        searchBar.addView(space(6));

        tvFilterBadge = makeChip("Filters", "#272727", "#FFFFFF");
        tvFilterBadge.setOnClickListener(v -> openFullFilterDialog());
        searchBar.addView(tvFilterBadge);
        searchBar.addView(space(4));

        TextView btnGo = makeChip("GO", "#FF2D2D", "#FFFFFF");
        btnGo.setOnClickListener(v -> runSearch());
        searchBar.addView(btnGo);
        searchBar.addView(space(3));

        TextView btnMenu = makeChip("⋮", "#1C1C1C", "#FFFFFF");
        btnMenu.setBackground(round("#1C1C1C", 18, null));
        btnMenu.setOnClickListener(this::showToolsMenu);
        searchBar.addView(btnMenu);
        root.addView(searchBar);

        // One-tap Lenses carousel
        HorizontalScrollView lensScroll = new HorizontalScrollView(host);
        lensScroll.setHorizontalScrollBarEnabled(false);
        lensRow = new LinearLayout(host);
        lensRow.setOrientation(LinearLayout.HORIZONTAL);
        lensRow.setPadding(dp(10), dp(2), dp(10), dp(4));
        lensScroll.addView(lensRow);
        root.addView(lensScroll);

        // Removable active chips
        HorizontalScrollView chipScroll = new HorizontalScrollView(host);
        chipScroll.setHorizontalScrollBarEnabled(false);
        activeChipRow = new LinearLayout(host);
        activeChipRow.setOrientation(LinearLayout.HORIZONTAL);
        activeChipRow.setPadding(dp(10), dp(0), dp(10), dp(4));
        chipScroll.addView(activeChipRow);
        root.addView(chipScroll);

        // Progress + status
        LinearLayout statusRow = new LinearLayout(host);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setPadding(dp(12), dp(2), dp(12), dp(4));

        tvStatus = new TextView(host);
        tvStatus.setText("Ready • runs inside ReVanced YouTube");
        tvStatus.setTextColor(MUTED);
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        statusRow.addView(tvStatus, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        btnStop = makeChip("Stop", "#3D1E1E", "#FF9999");
        btnStop.setVisibility(View.GONE);
        btnStop.setOnClickListener(v -> cancelFlag.set(true));
        statusRow.addView(btnStop);
        root.addView(statusRow);

        progressBar = new ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setIndeterminate(true);
        progressBar.setVisibility(View.GONE);
        root.addView(progressBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        // Results ListView
        ListView list = new ListView(host);
        list.setDivider(null);
        list.setDividerHeight(dp(8));
        list.setPadding(0, dp(2), 0, dp(18));
        list.setClipToPadding(false);
        adapter = new ResultAdapter();
        list.setAdapter(adapter);
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        dialog.setContentView(root);
        dialog.setOnDismissListener(d -> cleanupExecutors());
        dialog.show();

        refreshLensBar();
        refreshActiveChips();
        if (autoRun && (!currentSpec.query.trim().isEmpty() || !etSearch.getText().toString().trim().isEmpty())) {
            runSearch();
        }
    }

    private void openFullFilterDialog() {
        String typed = etSearch.getText().toString().trim();
        FilterSpec base = currentSpec.copy();
        if (!typed.isEmpty() && QueryDslParser.containsUltraOperators(typed)) {
            base = QueryDslParser.parseInto(typed, new FilterSpec());
        } else if (!typed.isEmpty()) {
            base.query = typed;
        }
        FilterDialog.show(host, base, store, (spec, triggerSearch) -> {
            currentSpec = spec;
            store.saveLastFilter(currentSpec);
            etSearch.setText(QueryDslParser.toDsl(currentSpec));
            refreshLensBar();
            refreshActiveChips();
            if (triggerSearch) runSearch();
            else applyFilterToCached();
        });
    }

    private void runSearch() {
        hideKeyboard();
        String typed = etSearch.getText().toString().trim();
        if (typed.isEmpty()) {
            Toast.makeText(host, "Enter a search query", Toast.LENGTH_SHORT).show();
            return;
        }
        if (QueryDslParser.containsUltraOperators(typed) || typed.contains("\"") || typed.contains("#") || typed.contains(" -")) {
            // Preserve existing UI fields not overridden by DSL
            currentSpec = QueryDslParser.parseInto(typed, currentSpec);
        } else {
            currentSpec.query = typed;
        }
        store.saveLastFilter(currentSpec);
        store.addHistory(typed);
        refreshActiveChips();

        cancelFlag.set(false);
        progressBar.setVisibility(View.VISIBLE);
        btnStop.setVisibility(View.VISIBLE);
        tvStatus.setText("Searching YouTube InnerTube…");

        final FilterSpec runSpec = currentSpec.copy();
        searchExec.execute(() -> {
            InnerTubeClient.SearchOutput out = client.executeSearch(
                    runSpec,
                    store.getBlockedChannels(),
                    store.getWatchedIds(),
                    cancelFlag,
                    (status, matchedSoFar, totalScanned) -> mainHandler.post(() -> {
                        if (dialog == null || !dialog.isShowing()) return;
                        tvStatus.setText(status);
                        if (!matchedSoFar.isEmpty()) {
                            displayed = new ArrayList<>(matchedSoFar);
                            adapter.notifyDataSetChanged();
                        }
                    })
            );
            mainHandler.post(() -> {
                if (dialog == null || !dialog.isShowing()) return;
                progressBar.setVisibility(View.GONE);
                btnStop.setVisibility(View.GONE);
                if (!out.error.isEmpty()) {
                    tvStatus.setText("⚠ " + out.error);
                    return;
                }
                rawResults = out.allRaw;
                displayed = out.matched;
                adapter.notifyDataSetChanged();
                String extra = runSpec.needsDeepScan() ? " • Deep-scanned" : "";
                String state = out.cancelled ? " (stopped)" : "";
                tvStatus.setText(displayed.size() + " matches / " + rawResults.size() + " scanned" + extra + state);
            });
        });
    }

    private void applyFilterToCached() {
        if (rawResults.isEmpty()) {
            tvStatus.setText("No cached results yet — tap GO");
            return;
        }
        ResultEvaluator ev = new ResultEvaluator(currentSpec, store.getBlockedChannels(), store.getWatchedIds());
        List<VideoItem> out = new ArrayList<>();
        for (VideoItem v : rawResults) {
            if (ev.matches(v)) out.add(v);
        }
        ev.sortResults(out);
        displayed = out;
        adapter.notifyDataSetChanged();
        tvStatus.setText("Instant re-filter: " + displayed.size() + " / " + rawResults.size() + " matches");
    }

    private List<FilterSpec> getAllPresets() {
        List<FilterSpec> all = new ArrayList<>();
        all.addAll(store.getCustomPresets());
        all.addAll(FilterSpec.builtInPresets());
        return all;
    }

    private void refreshLensBar() {
        lensRow.removeAllViews();
        TextView allLens = makeChip("All", FilterSpec.TYPE_ALL.equals(currentSpec.contentType) && currentSpec.countActiveFilters() == 0 ? "#FF3B30" : "#222222", "#FFFFFF");
        allLens.setOnClickListener(v -> {
            FilterSpec fresh = new FilterSpec();
            fresh.query = currentSpec.query;
            currentSpec = fresh;
            etSearch.setText(fresh.query);
            refreshLensBar();
            refreshActiveChips();
            if (!rawResults.isEmpty()) applyFilterToCached();
        });
        lensRow.addView(allLens);
        lensRow.addView(space(5));

        for (FilterSpec p : getAllPresets()) {
            boolean active = !p.presetName.isEmpty() && p.presetName.equalsIgnoreCase(currentSpec.presetName);
            TextView chip = makeChip(p.presetName, active ? "#FF3B30" : "#222222", active ? "#FFFFFF" : "#DDDDDD");
            chip.setOnClickListener(v -> {
                String q = currentSpec.query;
                if (q.isEmpty()) q = etSearch.getText().toString().trim();
                FilterSpec next = p.copy();
                next.query = q;
                currentSpec = next;
                store.saveLastFilter(currentSpec);
                etSearch.setText(QueryDslParser.toDsl(currentSpec));
                refreshLensBar();
                refreshActiveChips();
                if (!rawResults.isEmpty() && !next.needsDeepScan() && !next.needsSubs()) {
                    applyFilterToCached();
                } else if (!next.query.isEmpty()) {
                    runSearch();
                }
            });
            lensRow.addView(chip);
            lensRow.addView(space(5));
        }
    }

    private void refreshActiveChips() {
        int count = currentSpec.countActiveFilters();
        tvFilterBadge.setText(count > 0 ? "Filters (" + count + ")" : "Filters");
        tvFilterBadge.setBackground(round(count > 0 ? "#1D4E89" : "#262626", 16, count > 0 ? "#3EA6FF" : "#444444"));

        activeChipRow.removeAllViews();
        if (!FilterSpec.TYPE_ALL.equals(currentSpec.contentType))
            addRemovableChip("Mode: " + currentSpec.contentType.toUpperCase(), () -> currentSpec.contentType = FilterSpec.TYPE_ALL);
        if (!currentSpec.titleMust.isEmpty())
            addRemovableChip("Title: " + currentSpec.titleMust, () -> currentSpec.titleMust = "");
        if (!currentSpec.descMust.isEmpty())
            addRemovableChip("Desc: " + currentSpec.descMust, () -> currentSpec.descMust = "");
        if (!currentSpec.hashtagsMust.isEmpty())
            addRemovableChip("#" + currentSpec.hashtagsMust, () -> currentSpec.hashtagsMust = "");
        if (!currentSpec.seoTagsMust.isEmpty())
            addRemovableChip("Tag: " + currentSpec.seoTagsMust, () -> currentSpec.seoTagsMust = "");
        if (!currentSpec.linksMust.isEmpty())
            addRemovableChip("Link: " + currentSpec.linksMust, () -> currentSpec.linksMust = "");
        if (!currentSpec.chapterMust.isEmpty())
            addRemovableChip("Ch: " + currentSpec.chapterMust, () -> currentSpec.chapterMust = "");
        if (!currentSpec.captionMust.isEmpty())
            addRemovableChip("Said: " + currentSpec.captionMust, () -> currentSpec.captionMust = "");
        if (!currentSpec.excludeWords.isEmpty())
            addRemovableChip("-" + currentSpec.excludeWords, () -> currentSpec.excludeWords = "");
        if (currentSpec.lastMinutes > 0)
            addRemovableChip("Last " + currentSpec.lastMinutes + "m", () -> currentSpec.lastMinutes = 0);
        if (currentSpec.afterEpochMs > 0)
            addRemovableChip("After " + QueryDslParser.formatIsoShort(currentSpec.afterEpochMs), () -> currentSpec.afterEpochMs = -1);
        if (currentSpec.beforeEpochMs > 0)
            addRemovableChip("Before " + QueryDslParser.formatIsoShort(currentSpec.beforeEpochMs), () -> currentSpec.beforeEpochMs = -1);
        if (currentSpec.minDurationSec >= 0 || currentSpec.maxDurationSec >= 0)
            addRemovableChip("Dur " + (currentSpec.minDurationSec >= 0 ? VideoItem.formatDuration(currentSpec.minDurationSec) : "0")
                            + "–" + (currentSpec.maxDurationSec >= 0 ? VideoItem.formatDuration(currentSpec.maxDurationSec) : "∞"),
                    () -> { currentSpec.minDurationSec = -1; currentSpec.maxDurationSec = -1; });
        if (currentSpec.minViews >= 0 || currentSpec.maxViews >= 0)
            addRemovableChip("Views", () -> { currentSpec.minViews = -1; currentSpec.maxViews = -1; });
        if (currentSpec.minOutlier >= 0)
            addRemovableChip("Outlier ≥" + currentSpec.minOutlier + "x", () -> currentSpec.minOutlier = -1);
        if (currentSpec.feat4K) addRemovableChip("4K", () -> currentSpec.feat4K = false);
        if (currentSpec.featCreativeCommons) addRemovableChip("CC-BY", () -> currentSpec.featCreativeCommons = false);
        if (!FilterSpec.SORT_RELEVANCE.equals(currentSpec.sortBy))
            addRemovableChip("Sort: " + currentSpec.sortBy, () -> currentSpec.sortBy = FilterSpec.SORT_RELEVANCE);
    }

    private void addRemovableChip(String label, Runnable onRemove) {
        TextView chip = makeChip(label + "  ×", "#1A2E44", "#8CD0FF");
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        chip.setOnClickListener(v -> {
            onRemove.run();
            store.saveLastFilter(currentSpec);
            etSearch.setText(QueryDslParser.toDsl(currentSpec));
            refreshActiveChips();
            refreshLensBar();
            if (!rawResults.isEmpty()) applyFilterToCached();
        });
        activeChipRow.addView(chip);
        activeChipRow.addView(space(5));
    }

    private void showToolsMenu(View anchor) {
        PopupMenu m = new PopupMenu(host, anchor);
        m.getMenu().add(0, 1, 1, "Search History");
        m.getMenu().add(0, 2, 2, "Copy yt-dlp Batch Command");
        m.getMenu().add(0, 3, 3, "Share Matched URLs");
        m.getMenu().add(0, 4, 4, "Copy DSL Query");
        m.getMenu().add(0, 5, 5, "Clear Deep-Scan Cache");
        m.getMenu().add(0, 6, 6, "Clear Blocked Channels (" + store.getBlockedChannels().size() + ")");
        m.getMenu().add(0, 7, 7, "Clear Watched History (" + store.getWatchedIds().size() + ")");
        m.getMenu().add(0, 8, 8, store.isPillEnabled() ? "Hide Floating Ω Pill" : "Show Floating Ω Pill");
        m.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1: showHistoryDialog(); break;
                case 2: copyYtDlp(); break;
                case 3: shareUrls(); break;
                case 4: copyText("DSL", QueryDslParser.toDsl(currentSpec)); break;
                case 5: InnerTubeClient.clearCaches(); Toast.makeText(host, "Cache cleared", Toast.LENGTH_SHORT).show(); break;
                case 6: store.clearBlockedChannels(); if (!rawResults.isEmpty()) applyFilterToCached(); break;
                case 7: store.clearWatched(); Toast.makeText(host, "Watched history cleared", Toast.LENGTH_SHORT).show(); break;
                case 8: {
                    boolean next = !store.isPillEnabled();
                    store.setHookPrefs(next, store.isInterceptDsl(), store.isInterceptAll());
                    MainHook.syncPillVisibility(host, next);
                    Toast.makeText(host, next ? "Floating Ω pill enabled" : "Floating Ω pill hidden", Toast.LENGTH_SHORT).show();
                    break;
                }
            }
            return true;
        });
        m.show();
    }

    private void showHistoryDialog() {
        List<String> h = store.getHistory();
        if (h.isEmpty()) {
            Toast.makeText(host, "No history yet", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(host, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Recent Ultra Searches")
                .setItems(h.toArray(new String[0]), (d, which) -> {
                    etSearch.setText(h.get(which));
                    runSearch();
                })
                .show();
    }

    private void playInRevanced(String url, String videoId) {
        if (videoId != null && !videoId.isEmpty()) store.markWatched(videoId);
        dismissClean();
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        i.setPackage(host.getPackageName());
        i.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try {
            host.startActivity(i);
        } catch (Exception e) {
            host.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        }
    }

    private void dismissClean() {
        cancelFlag.set(true);
        try {
            if (dialog != null && dialog.isShowing()) dialog.dismiss();
        } catch (Throwable ignored) {}
    }

    private void cleanupExecutors() {
        cancelFlag.set(true);
        searchExec.shutdownNow();
        thumbExec.shutdownNow();
    }

    private void copyYtDlp() {
        if (displayed.isEmpty()) return;
        StringBuilder sb = new StringBuilder("yt-dlp ");
        for (int i = 0; i < Math.min(displayed.size(), 25); i++) {
            sb.append('"').append(displayed.get(i).getWatchUrl()).append("\" ");
        }
        copyText("yt-dlp command", sb.toString().trim());
    }

    private void shareUrls() {
        if (displayed.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        for (VideoItem v : displayed) {
            sb.append(v.title).append('\n').append(v.getWatchUrl()).append("\n\n");
        }
        Intent si = new Intent(Intent.ACTION_SEND);
        si.setType("text/plain");
        si.putExtra(Intent.EXTRA_TEXT, sb.toString().trim());
        host.startActivity(Intent.createChooser(si, "Share filtered results"));
    }

    private void copyText(String label, String val) {
        ClipboardManager cm = (ClipboardManager) host.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, val));
        Toast.makeText(host, "Copied " + label, Toast.LENGTH_SHORT).show();
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) host.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && etSearch != null) imm.hideSoftInputFromWindow(etSearch.getWindowToken(), 0);
    }

    // ---- Result Adapter ----

    private class ResultAdapter extends BaseAdapter {
        @Override public int getCount() { return displayed.size(); }
        @Override public Object getItem(int pos) { return displayed.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            VideoItem v = displayed.get(pos);

            LinearLayout card = new LinearLayout(host);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackgroundColor(BG);
            card.setPadding(0, 0, 0, dp(10));

            // Native YouTube-style FULL-WIDTH 16:9 thumbnail
            int screenW = host.getResources().getDisplayMetrics().widthPixels;
            int thumbH = Math.min((int) (screenW * 9f / 16f), dp(220));
            FrameLayout thBox = new FrameLayout(host);
            thBox.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, thumbH));
            thBox.setBackgroundColor(Color.parseColor("#1E1E1E"));

            ImageView iv = new ImageView(host);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thBox.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            loadThumb(v.thumbnailUrl, iv);

            String badgeTxt = v.isLive ? "LIVE" : v.isUpcoming ? "UPCOMING"
                    : ("short".equals(v.kind) || v.isShortsHeuristic) ? "SHORT " + v.durationText
                    : v.durationText;
            if (!badgeTxt.trim().isEmpty()) {
                TextView db = new TextView(host);
                db.setText(badgeTxt.trim());
                db.setTextColor(Color.WHITE);
                db.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                db.setTypeface(Typeface.DEFAULT_BOLD);
                db.setBackground(round(v.isLive ? "#E0FF2D2D" : "#CC000000", 5, null));
                db.setPadding(dp(6), dp(2), dp(6), dp(2));
                FrameLayout.LayoutParams dblp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM | Gravity.END);
                dblp.setMargins(0, 0, dp(8), dp(8));
                thBox.addView(db, dblp);
            }
            card.addView(thBox);

            // Title + metadata row below thumbnail (just like native YouTube feed!)
            LinearLayout infoRow = new LinearLayout(host);
            infoRow.setOrientation(LinearLayout.HORIZONTAL);
            infoRow.setPadding(dp(12), dp(10), dp(6), dp(2));

            LinearLayout meta = new LinearLayout(host);
            meta.setOrientation(LinearLayout.VERTICAL);
            meta.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView tvTitle = new TextView(host);
            tvTitle.setText(v.title);
            tvTitle.setTextColor(TXT);
            tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
            tvTitle.setMaxLines(2);
            tvTitle.setEllipsize(TextUtils.TruncateAt.END);
            meta.addView(tvTitle);

            StringBuilder stats = new StringBuilder();
            if (!v.channelName.isEmpty()) stats.append(v.channelName);
            if (v.verified) stats.append(" ✓");
            if (v.subscriberCount > 0) stats.append(" (").append(VideoItem.formatCount(v.subscriberCount)).append(")");
            if (v.viewCount >= 0) {
                if (stats.length() > 0) stats.append(" • ");
                stats.append(VideoItem.formatCount(v.viewCount)).append(" views");
            }
            if (v.exactTimestamp && v.publishEpochMs > 0) {
                if (stats.length() > 0) stats.append(" • ");
                stats.append(new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date(v.publishEpochMs)));
            } else if (!v.publishedText.isEmpty()) {
                if (stats.length() > 0) stats.append(" • ");
                stats.append(v.publishedText);
            }
            if (v.viewsPerHour >= 10) stats.append(" • ").append(VideoItem.formatCount((long) v.viewsPerHour)).append("/h");
            TextView tvStats = new TextView(host);
            tvStats.setText(stats.toString());
            tvStats.setTextColor(MUTED);
            tvStats.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            tvStats.setMaxLines(2);
            tvStats.setPadding(0, dp(3), 0, 0);
            meta.addView(tvStats);
            infoRow.addView(meta);

            TextView more = new TextView(host);
            more.setText("⋮");
            more.setTextColor(MUTED);
            more.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
            more.setPadding(dp(10), dp(2), dp(8), dp(10));
            more.setOnClickListener(btn -> showItemMenu(btn, v));
            infoRow.addView(more);
            card.addView(infoRow);

            LinearLayout badges = new LinearLayout(host);
            badges.setOrientation(LinearLayout.HORIZONTAL);
            badges.setPadding(dp(12), dp(4), dp(12), 0);
            if (v.has4K) addTinyBadge(badges, "4K", "#3D2B00", "#FFD60A");
            if (v.isCreativeCommons) addTinyBadge(badges, "CC-BY", "#173620", "#4ADE80");
            if (v.hasCC) addTinyBadge(badges, "CC", "#252525", "#DDDDDD");
            if (v.outlierScore >= 1.5) addTinyBadge(badges, String.format(Locale.US, "OUTLIER %.1fx", v.outlierScore), "#3D1528", "#FF6B9E");
            for (int i = 0; i < Math.min(4, v.matchReasons.size()); i++) {
                addTinyBadge(badges, v.matchReasons.get(i), "#18334E", "#7CCBFF");
            }
            if (badges.getChildCount() > 0) {
                HorizontalScrollView hs = new HorizontalScrollView(host);
                hs.setHorizontalScrollBarEnabled(false);
                hs.addView(badges);
                card.addView(hs);
            }

            if (!v.highlightSnippet.isEmpty()) {
                TextView snip = new TextView(host);
                snip.setText(v.highlightSnippet);
                snip.setTextColor(Color.parseColor("#C8E6FF"));
                snip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                snip.setMaxLines(2);
                snip.setEllipsize(TextUtils.TruncateAt.END);
                snip.setBackground(round("#122333", 6, "#234260"));
                snip.setPadding(dp(8), dp(5), dp(8), dp(5));
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                slp.setMargins(dp(12), dp(6), dp(12), 0);
                card.addView(snip, slp);
            }

            card.setOnClickListener(x -> playInRevanced(v.getWatchUrl(), v.id));
            return card;
        }
    }

    private void showItemMenu(View anchor, VideoItem v) {
        PopupMenu m = new PopupMenu(host, anchor);
        m.getMenu().add(0, 1, 1, v.jumpToSec > 0
                ? "Play at " + VideoItem.formatDuration(v.jumpToSec)
                : "Play in ReVanced YouTube");
        if (!v.channelId.isEmpty()) m.getMenu().add(0, 2, 2, "Open Channel");
        m.getMenu().add(0, 3, 3, "Block Channel: " + v.channelName);
        m.getMenu().add(0, 4, 4, "Copy URL");
        m.getMenu().add(0, 5, 5, "Copy yt-dlp");
        if (!v.seoTags.isEmpty()) m.getMenu().add(0, 6, 6, "View Hidden SEO Tags (" + v.seoTags.size() + ")");
        if (!v.chapters.isEmpty()) m.getMenu().add(0, 7, 7, "Jump to Chapter (" + v.chapters.size() + ")");
        m.setOnMenuItemClickListener(mi -> {
            switch (mi.getItemId()) {
                case 1: playInRevanced(v.getWatchUrl(), v.id); break;
                case 2: playInRevanced("https://www.youtube.com/channel/" + v.channelId, ""); break;
                case 3:
                    store.blockChannel(!v.channelId.isEmpty() ? v.channelId : v.channelName);
                    store.blockChannel(v.channelName);
                    applyFilterToCached();
                    break;
                case 4: copyText("URL", v.getWatchUrl()); break;
                case 5: copyText("yt-dlp", "yt-dlp \"" + v.getWatchUrl() + "\""); break;
                case 6:
                    new AlertDialog.Builder(host, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle("Hidden SEO Tags")
                            .setMessage(TextUtils.join(", ", v.seoTags))
                            .setPositiveButton("Close", null)
                            .show();
                    break;
                case 7: {
                    String[] chs = new String[v.chapters.size()];
                    for (int i = 0; i < v.chapters.size(); i++) {
                        VideoItem.Chapter ch = v.chapters.get(i);
                        chs[i] = VideoItem.formatDuration(ch.seconds) + "  " + ch.title;
                    }
                    new AlertDialog.Builder(host, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle("Jump to Chapter")
                            .setItems(chs, (d, which) -> playInRevanced(v.getWatchUrlAt(v.chapters.get(which).seconds), v.id))
                            .show();
                    break;
                }
            }
            return true;
        });
        m.show();
    }

    private void loadThumb(String url, ImageView iv) {
        iv.setTag(url);
        iv.setImageDrawable(null);
        if (url == null || url.isEmpty()) return;
        Bitmap cached = thumbCache.get(url);
        if (cached != null) { iv.setImageBitmap(cached); return; }
        thumbExec.execute(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(6000);
                c.setReadTimeout(6000);
                try (InputStream is = c.getInputStream()) {
                    Bitmap bm = BitmapFactory.decodeStream(is);
                    if (bm != null) {
                        thumbCache.put(url, bm);
                        mainHandler.post(() -> {
                            if (url.equals(iv.getTag())) iv.setImageBitmap(bm);
                        });
                    }
                }
            } catch (Exception ignored) {}
        });
    }

    private void addTinyBadge(LinearLayout row, String txt, String bg, String fg) {
        TextView b = new TextView(host);
        b.setText(txt);
        b.setTextColor(Color.parseColor(fg));
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(round(bg, 6, null));
        b.setPadding(dp(6), dp(2), dp(6), dp(2));
        row.addView(b);
        row.addView(space(4));
    }

    private TextView makeChip(String text, String bgHex, String fgHex) {
        TextView tv = new TextView(host);
        tv.setText(text);
        tv.setTextColor(Color.parseColor(fgHex));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setBackground(round(bgHex, 16, "#404040"));
        tv.setPadding(dp(11), dp(6), dp(11), dp(6));
        return tv;
    }

    private GradientDrawable round(String fillHex, float rDp, String strokeHex) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.parseColor(fillHex));
        g.setCornerRadius(dp(rDp));
        if (strokeHex != null) g.setStroke(Math.max(1, dp(0.75f)), Color.parseColor(strokeHex));
        return g;
    }

    private View space(int dpW) {
        View v = new View(host);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(dpW), dp(dpW)));
        return v;
    }

    private int dp(float dp) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, host.getResources().getDisplayMetrics());
    }
}
