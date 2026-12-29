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
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Shader;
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
import android.widget.AbsListView;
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
 * Native YouTube-styled IN-PROCESS results feed with TRUE INFINITE SCROLL
 * (InnerTube continuation pagination + circular channel avatars + ViewHolder recycling).
 */
public class UltraResultsOverlay {

    private static final int BG = Color.parseColor("#0F0F0F");
    private static final int TXT = Color.parseColor("#F1F1F1");
    private static final int MUTED = Color.parseColor("#AAAAAA");

    /** In-process state preserved across video playback so filter + infinite scroll + pixel position never reset! */
    public static class SavedState {
        public FilterSpec spec;
        public InnerTubeClient.SearchSession session;
        public List<VideoItem> rawResults = new ArrayList<>();
        public List<VideoItem> displayed = new ArrayList<>();
        public int scrollIndex = 0;
        public int scrollTop = 0;
        public boolean showReturnChip = false;
        public final java.util.Set<String> viewedIds = new java.util.HashSet<>();
    }

    private static volatile SavedState sSaved = null;
    private static final java.util.Set<String> sSessionViewed = new java.util.HashSet<>();

    public static boolean hasSavedState() {
        return sSaved != null && !sSaved.displayed.isEmpty();
    }

    public static boolean shouldShowReturnChip() {
        return sSaved != null && sSaved.showReturnChip && !sSaved.displayed.isEmpty();
    }

    public static int getSavedCount() {
        return sSaved != null ? sSaved.displayed.size() : 0;
    }

    public static void dismissReturnChip() {
        if (sSaved != null) sSaved.showReturnChip = false;
    }

    public static void resumeSaved(Activity host) {
        if (host == null || host.isFinishing() || !hasSavedState()) return;
        SavedState snap = sSaved;
        snap.showReturnChip = false;
        MainHook.syncReturnChip(host, false);
        new UltraResultsOverlay(host, snap.spec).openWithState(snap);
    }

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
    private InnerTubeClient.SearchSession session;
    private List<VideoItem> rawResults = new ArrayList<>();
    private List<VideoItem> displayed = new ArrayList<>();
    private volatile boolean isLoading = false;
    private volatile boolean isInitialLoad = false;
    private int autoFillEmptyBatches = 0;

    private EditText etSearch;
    private TextView tvFilterBadge;
    private ProgressBar topProgress;
    private LinearLayout lensRow;
    private LinearLayout activeChipRow;
    private HorizontalScrollView activeChipScroll;
    private ListView listView;
    private ResultAdapter adapter;

    // Infinite scroll footer
    private LinearLayout footerRoot;
    private ProgressBar footerSpinner;
    private TextView footerText;

    public static void show(Activity host, FilterSpec spec, boolean autoRun) {
        if (host == null || host.isFinishing()) return;
        MainHook.syncReturnChip(host, false);
        new UltraResultsOverlay(host, spec).open(autoRun, null);
    }

    private UltraResultsOverlay(Activity host, FilterSpec initial) {
        this.host = host;
        this.store = new Store(host);
        this.currentSpec = initial != null ? initial.copy() : new FilterSpec();
        int maxMemKb = (int) (Runtime.getRuntime().maxMemory() / 1024);
        this.thumbCache = new LruCache<String, Bitmap>(Math.max(3072, Math.min(12288, maxMemKb / 16))) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return value.getByteCount() / 1024;
            }
        };
    }

    private void openWithState(SavedState restore) {
        open(false, restore);
    }

    private void open(boolean autoRun, final SavedState restore) {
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

        // Clean native YouTube-style single-row toolbar
        LinearLayout searchBar = new LinearLayout(host);
        searchBar.setOrientation(LinearLayout.HORIZONTAL);
        searchBar.setGravity(Gravity.CENTER_VERTICAL);
        searchBar.setPadding(dp(6), dp(8), dp(6), dp(6));

        TextView btnBack = makeIconBtn("←", 18);
        btnBack.setOnClickListener(v -> dismissClean());
        searchBar.addView(btnBack);

        // Rounded YouTube-style search pill with inline clear button
        LinearLayout inputPill = new LinearLayout(host);
        inputPill.setOrientation(LinearLayout.HORIZONTAL);
        inputPill.setGravity(Gravity.CENTER_VERTICAL);
        inputPill.setBackground(round("#222222", 20, null));
        inputPill.setPadding(dp(12), dp(2), dp(6), dp(2));

        etSearch = new EditText(host);
        etSearch.setHint("Search YouTube");
        etSearch.setHintTextColor(Color.parseColor("#888888"));
        etSearch.setTextColor(TXT);
        etSearch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        etSearch.setSingleLine(true);
        etSearch.setBackground(null);
        etSearch.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        etSearch.setPadding(0, dp(7), dp(4), dp(7));
        etSearch.setText(QueryDslParser.toDsl(currentSpec));
        etSearch.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                    || (ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER && ev.getAction() == KeyEvent.ACTION_DOWN)) {
                startNewSearch();
                return true;
            }
            return false;
        });
        inputPill.addView(etSearch, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnClear = new TextView(host);
        btnClear.setText("×");
        btnClear.setTextColor(Color.parseColor("#999999"));
        btnClear.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        btnClear.setPadding(dp(8), dp(2), dp(8), dp(2));
        btnClear.setOnClickListener(v -> {
            etSearch.setText("");
            etSearch.requestFocus();
        });
        inputPill.addView(btnClear);

        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        pillLp.setMargins(dp(4), 0, dp(6), 0);
        searchBar.addView(inputPill, pillLp);

        tvFilterBadge = makeChip("Filters", "#272727", "#FFFFFF");
        tvFilterBadge.setOnClickListener(v -> openFullFilterDialog());
        searchBar.addView(tvFilterBadge);

        TextView btnMenu = makeIconBtn("⋮", 19);
        btnMenu.setOnClickListener(this::showToolsMenu);
        searchBar.addView(btnMenu);
        root.addView(searchBar);

        // Native YouTube-style filter chip row (Lenses)
        HorizontalScrollView lensScroll = new HorizontalScrollView(host);
        lensScroll.setHorizontalScrollBarEnabled(false);
        lensRow = new LinearLayout(host);
        lensRow.setOrientation(LinearLayout.HORIZONTAL);
        lensRow.setPadding(dp(10), dp(2), dp(10), dp(6));
        lensScroll.addView(lensRow);
        root.addView(lensScroll);

        // Removable active filter chips (hidden automatically when none active!)
        activeChipScroll = new HorizontalScrollView(host);
        activeChipScroll.setHorizontalScrollBarEnabled(false);
        activeChipRow = new LinearLayout(host);
        activeChipRow.setOrientation(LinearLayout.HORIZONTAL);
        activeChipRow.setPadding(dp(10), 0, dp(10), dp(6));
        activeChipScroll.addView(activeChipRow);
        root.addView(activeChipScroll);

        // Quiet hairline loading indicator (no "scraping/scanning" text bar!)
        topProgress = new ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal);
        topProgress.setIndeterminate(true);
        topProgress.setVisibility(View.GONE);
        root.addView(topProgress, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2)));

        // Infinite-scroll ListView with native footer spinner
        listView = new ListView(host);
        listView.setDivider(null);
        listView.setDividerHeight(dp(6));
        listView.setPadding(0, dp(2), 0, dp(12));
        listView.setClipToPadding(false);

        footerRoot = new LinearLayout(host);
        footerRoot.setOrientation(LinearLayout.HORIZONTAL);
        footerRoot.setGravity(Gravity.CENTER);
        footerRoot.setPadding(dp(16), dp(18), dp(16), dp(28));
        footerSpinner = new ProgressBar(host, null, android.R.attr.progressBarStyleSmall);
        footerSpinner.setVisibility(View.GONE);
        footerRoot.addView(footerSpinner);
        footerRoot.addView(space(10));
        footerText = new TextView(host);
        footerText.setTextColor(MUTED);
        footerText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        footerText.setText("");
        footerRoot.addView(footerText);
        footerRoot.setOnClickListener(v -> {
            if (!isLoading && session != null && session.hasMore) {
                loadMoreBatch(false);
            }
        });
        listView.addFooterView(footerRoot, null, false);

        adapter = new ResultAdapter();
        listView.setAdapter(adapter);

        // TRUE INFINITE SCROLL listener
        listView.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {}

            @Override
            public void onScroll(AbsListView view, int firstVisible, int visibleCount, int totalCount) {
                if (isLoading || session == null || !session.hasMore || totalCount <= 1) return;
                if (firstVisible + visibleCount >= totalCount - 4) {
                    loadMoreBatch(false);
                }
            }
        });

        root.addView(listView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        dialog.setContentView(root);
        dialog.setOnCancelListener(d -> captureState(false));
        dialog.setOnDismissListener(d -> {
            if (!leavingForPlayback) {
                captureState(false);
            }
            cleanupExecutors();
        });
        dialog.show();

        if (restore != null) {
            this.currentSpec = restore.spec != null ? restore.spec.copy() : new FilterSpec();
            this.session = restore.session;
            this.rawResults = new ArrayList<>(restore.rawResults);
            this.displayed = new ArrayList<>(restore.displayed);
            if (restore.viewedIds != null) sSessionViewed.addAll(restore.viewedIds);
            etSearch.setText(QueryDslParser.toDsl(currentSpec));
            refreshLensBar();
            refreshActiveChips();
            adapter.notifyDataSetChanged();
            if (session != null && session.hasMore) {
                footerSpinner.setVisibility(View.GONE);
                footerText.setText("Scroll for more");
            } else {
                footerSpinner.setVisibility(View.GONE);
                footerText.setText(displayed.isEmpty() ? "No matching videos found" : "End of results");
            }
            final int idx = restore.scrollIndex;
            final int top = restore.scrollTop;
            listView.post(() -> listView.setSelectionFromTop(idx, top));
        } else {
            refreshLensBar();
            refreshActiveChips();
            if (autoRun && (!currentSpec.query.trim().isEmpty() || !etSearch.getText().toString().trim().isEmpty())) {
                startNewSearch();
            }
        }
    }

    private boolean leavingForPlayback = false;

    private void captureState(boolean showReturnChip) {
        if (displayed == null || displayed.isEmpty()) return;
        SavedState st = new SavedState();
        st.spec = currentSpec.copy();
        st.session = session;
        st.rawResults = new ArrayList<>(rawResults);
        st.displayed = new ArrayList<>(displayed);
        st.showReturnChip = showReturnChip;
        st.viewedIds.addAll(sSessionViewed);
        if (listView != null) {
            st.scrollIndex = listView.getFirstVisiblePosition();
            View first = listView.getChildAt(0);
            st.scrollTop = first != null ? first.getTop() : 0;
        }
        sSaved = st;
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
            if (triggerSearch) startNewSearch();
            else applyFilterToCached();
        });
    }

    private void startNewSearch() {
        hideKeyboard();
        String typed = etSearch.getText().toString().trim();
        if (typed.isEmpty()) {
            Toast.makeText(host, "Enter a search query", Toast.LENGTH_SHORT).show();
            return;
        }
        if (QueryDslParser.containsUltraOperators(typed) || typed.contains("\"") || typed.contains("#") || typed.contains(" -")) {
            currentSpec = QueryDslParser.parseInto(typed, currentSpec);
        } else {
            currentSpec.query = typed;
        }
        store.saveLastFilter(currentSpec);
        store.addHistory(typed);
        refreshActiveChips();

        cancelFlag.set(true);
        cancelFlag.set(false);
        session = new InnerTubeClient.SearchSession(currentSpec);
        rawResults.clear();
        displayed.clear();
        autoFillEmptyBatches = 0;
        adapter.notifyDataSetChanged();
        listView.setSelection(0);

        loadMoreBatch(true);
    }

    private void loadMoreBatch(boolean firstBatch) {
        if (isLoading || session == null || !session.hasMore) return;
        isLoading = true;
        isInitialLoad = firstBatch;

        if (firstBatch) {
            topProgress.setVisibility(View.VISIBLE);
            footerSpinner.setVisibility(View.VISIBLE);
            footerText.setText("Loading videos…");
        } else {
            footerSpinner.setVisibility(View.VISIBLE);
            footerText.setText("Loading more…");
        }

        final InnerTubeClient.SearchSession activeSession = session;
        final FilterSpec runSpec = activeSession.spec;
        final int pagesPerBatch = firstBatch ? Math.max(2, Math.min(3, runSpec.maxPages)) : 2;
        final int goalMatches = firstBatch ? 12 : 8;

        searchExec.execute(() -> {
            InnerTubeClient.SearchOutput out = client.fetchNextBatch(
                    activeSession,
                    pagesPerBatch,
                    goalMatches,
                    store.getBlockedChannels(),
                    store.getWatchedIds(),
                    cancelFlag,
                    (status, matchedSoFar, totalScanned) -> { /* keep UI quiet & native */ }
            );

            mainHandler.post(() -> {
                if (dialog == null || !dialog.isShowing() || session != activeSession) {
                    isLoading = false;
                    return;
                }
                isLoading = false;
                topProgress.setVisibility(View.GONE);

                if (!out.error.isEmpty()) {
                    footerSpinner.setVisibility(View.GONE);
                    footerText.setText(out.error);
                    return;
                }

                rawResults = out.allRaw;
                if (FilterSpec.SORT_RELEVANCE.equals(runSpec.sortBy)) {
                    // Pure append keeps scroll position rock-steady during infinite scrolling!
                    if (firstBatch) {
                        displayed = new ArrayList<>(out.matched);
                    } else {
                        for (VideoItem nv : out.newlyAdded) {
                            displayed.add(nv);
                        }
                    }
                } else {
                    int idx = listView.getFirstVisiblePosition();
                    View firstChild = listView.getChildAt(0);
                    int top = firstChild != null ? firstChild.getTop() : 0;
                    displayed = new ArrayList<>(out.matched);
                    adapter.notifyDataSetChanged();
                    if (!firstBatch) listView.setSelectionFromTop(idx, top);
                }
                adapter.notifyDataSetChanged();

                if (!out.hasMore) {
                    footerSpinner.setVisibility(View.GONE);
                    footerText.setText(displayed.isEmpty() ? "No matching videos found" : "End of results");
                } else if (displayed.size() < 8 && autoFillEmptyBatches < 6 && !out.cancelled) {
                    // Automatically dig deeper across waves when strict filters leave screen sparse!
                    autoFillEmptyBatches++;
                    loadMoreBatch(false);
                } else if (out.newlyAdded.isEmpty() && !out.cancelled) {
                    footerSpinner.setVisibility(View.GONE);
                    footerText.setText("Tap to load more");
                } else {
                    footerSpinner.setVisibility(View.GONE);
                    footerText.setText("Scroll for more");
                }
            });
        });
    }

    private void applyFilterToCached() {
        if (rawResults.isEmpty()) return;
        ResultEvaluator ev = new ResultEvaluator(currentSpec, store.getBlockedChannels(), store.getWatchedIds());
        List<VideoItem> out = new ArrayList<>();
        for (VideoItem v : rawResults) {
            if (ev.matches(v)) out.add(v);
        }
        ev.sortResults(out);
        displayed = out;
        adapter.notifyDataSetChanged();
        if (session != null && session.hasMore) {
            footerText.setText(displayed.size() < 6 ? "Tap to load more" : "Scroll for more");
        }
    }

    private List<FilterSpec> getAllPresets() {
        List<FilterSpec> all = new ArrayList<>();
        all.addAll(store.getCustomPresets());
        all.addAll(FilterSpec.builtInPresets());
        return all;
    }

    private void refreshLensBar() {
        lensRow.removeAllViews();
        boolean isAll = FilterSpec.TYPE_ALL.equals(currentSpec.contentType) && currentSpec.countActiveFilters() == 0;
        TextView allLens = makeChip("All", isAll ? "#F1F1F1" : "#272727", isAll ? "#0F0F0F" : "#F1F1F1");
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
        lensRow.addView(space(6));

        for (FilterSpec p : getAllPresets()) {
            boolean active = !p.presetName.isEmpty() && p.presetName.equalsIgnoreCase(currentSpec.presetName);
            TextView chip = makeChip(p.presetName, active ? "#F1F1F1" : "#272727", active ? "#0F0F0F" : "#F1F1F1");
            chip.setOnClickListener(v -> {
                String q = currentSpec.query.isEmpty() ? etSearch.getText().toString().trim() : currentSpec.query;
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
                    startNewSearch();
                }
            });
            lensRow.addView(chip);
            lensRow.addView(space(6));
        }
    }

    private void refreshActiveChips() {
        int count = currentSpec.countActiveFilters();
        tvFilterBadge.setText(count > 0 ? "Filters (" + count + ")" : "Filters");
        tvFilterBadge.setBackground(round(count > 0 ? "#1F3B5C" : "#272727", 16, count > 0 ? "#3EA6FF" : null));
        tvFilterBadge.setTextColor(count > 0 ? Color.parseColor("#8CD0FF") : TXT);

        activeChipRow.removeAllViews();
        if (!FilterSpec.TYPE_ALL.equals(currentSpec.contentType))
            addRemovableChip(currentSpec.contentType.toUpperCase(Locale.ROOT), () -> currentSpec.contentType = FilterSpec.TYPE_ALL);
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
            addRemovableChip("Past " + QueryDslParser.formatAgeMinutes(currentSpec.lastMinutes), () -> currentSpec.lastMinutes = 0);
        if (currentSpec.afterEpochMs > 0)
            addRemovableChip("After " + QueryDslParser.formatIsoShort(currentSpec.afterEpochMs), () -> currentSpec.afterEpochMs = -1);
        if (currentSpec.beforeEpochMs > 0)
            addRemovableChip("Before " + QueryDslParser.formatIsoShort(currentSpec.beforeEpochMs), () -> currentSpec.beforeEpochMs = -1);
        if (currentSpec.minDurationSec >= 0 || currentSpec.maxDurationSec >= 0)
            addRemovableChip((currentSpec.minDurationSec >= 0 ? VideoItem.formatDuration(currentSpec.minDurationSec) : "0")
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

        activeChipScroll.setVisibility(activeChipRow.getChildCount() > 0 ? View.VISIBLE : View.GONE);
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
        if (isLoading) m.getMenu().add(0, 9, 0, "Stop Loading");
        m.getMenu().add(0, 10, 1, "Stats (" + displayed.size() + " shown / " + rawResults.size() + " fetched)");
        m.getMenu().add(0, 1, 2, "Search History");
        m.getMenu().add(0, 2, 3, "Copy yt-dlp Batch Command");
        m.getMenu().add(0, 3, 4, "Share Matched URLs");
        m.getMenu().add(0, 4, 5, "Copy DSL Query");
        m.getMenu().add(0, 5, 6, "Clear Cache");
        m.getMenu().add(0, 6, 7, "Clear Blocked Channels (" + store.getBlockedChannels().size() + ")");
        m.getMenu().add(0, 7, 8, "Clear Watched History (" + store.getWatchedIds().size() + ")");
        m.getMenu().add(0, 8, 9, store.isPillEnabled() ? "Hide Floating Ω Pill" : "Show Floating Ω Pill");
        m.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 9: cancelFlag.set(true); break;
                case 10:
                    String info = displayed.size() + " videos shown\n"
                            + rawResults.size() + " unique candidates fetched\n"
                            + (session != null ? "Pages loaded: " + session.pagesFetched
                                + "\nDiscovery wave: " + Math.min(session.waveIndex + 1, session.waves.size()) + "/" + session.waves.size()
                                + (session.waveIndex < session.waves.size() ? " (" + session.waves.get(session.waveIndex).label + ")" : " (done)")
                                + "\nMore available: " + session.hasMore : "");
                    new AlertDialog.Builder(host, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle("Filter Stats")
                            .setMessage(info)
                            .setPositiveButton("OK", null)
                            .show();
                    break;
                case 1: showHistoryDialog(); break;
                case 2: copyYtDlp(); break;
                case 3: shareUrls(); break;
                case 4: copyText("DSL", QueryDslParser.toDsl(currentSpec)); break;
                case 5: InnerTubeClient.clearCaches(); Toast.makeText(host, "Cache cleared", Toast.LENGTH_SHORT).show(); break;
                case 6: store.clearBlockedChannels(); if (!rawResults.isEmpty()) applyFilterToCached(); break;
                case 7: store.clearWatched(); Toast.makeText(host, "Watched cleared", Toast.LENGTH_SHORT).show(); break;
                case 8: {
                    boolean next = !store.isPillEnabled();
                    store.setHookPrefs(next, store.isInterceptDsl(), store.isInterceptAll());
                    MainHook.syncPillVisibility(host, next);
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
                .setTitle("Recent Searches")
                .setItems(h.toArray(new String[0]), (d, which) -> {
                    etSearch.setText(h.get(which));
                    startNewSearch();
                })
                .show();
    }

    private void playInRevanced(String url, String videoId) {
        if (videoId != null && !videoId.isEmpty()) {
            store.markWatched(videoId);
            sSessionViewed.add(videoId);
        }
        // Save exact scroll position, loaded infinite-scroll session & filters BEFORE hiding!
        leavingForPlayback = true;
        captureState(true);
        cancelFlag.set(true);
        try {
            if (dialog != null && dialog.isShowing()) dialog.dismiss();
        } catch (Throwable ignored) {}
        MainHook.syncReturnChip(host, true);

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
        leavingForPlayback = false;
        captureState(false);
        MainHook.syncReturnChip(host, false);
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

    // ---- ViewHolder-recycled Result Adapter (smooth 60fps infinite scroll!) ----

    private static class VH {
        ImageView thumb;
        ImageView avatar;
        TextView dur;
        TextView title;
        TextView stats;
        TextView more;
        HorizontalScrollView badgeScroll;
        LinearLayout badges;
        TextView snippet;
    }

    private class ResultAdapter extends BaseAdapter {
        @Override public int getCount() { return displayed.size(); }
        @Override public Object getItem(int pos) { return displayed.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            final VideoItem v = displayed.get(pos);
            VH h;
            if (convertView == null) {
                h = new VH();
                LinearLayout card = new LinearLayout(host);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setBackgroundColor(BG);
                card.setPadding(0, 0, 0, dp(10));

                int screenW = host.getResources().getDisplayMetrics().widthPixels;
                int thumbH = Math.min((int) (screenW * 9f / 16f), dp(224));
                FrameLayout thBox = new FrameLayout(host);
                thBox.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, thumbH));
                thBox.setBackgroundColor(Color.parseColor("#1D1D1D"));

                h.thumb = new ImageView(host);
                h.thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                thBox.addView(h.thumb, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                h.dur = new TextView(host);
                h.dur.setTextColor(Color.WHITE);
                h.dur.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                h.dur.setTypeface(Typeface.DEFAULT_BOLD);
                h.dur.setPadding(dp(6), dp(2), dp(6), dp(2));
                FrameLayout.LayoutParams dblp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM | Gravity.END);
                dblp.setMargins(0, 0, dp(8), dp(8));
                thBox.addView(h.dur, dblp);
                card.addView(thBox);

                // YouTube-style metadata row: [Avatar] [Title + Stats] [⋮]
                LinearLayout infoRow = new LinearLayout(host);
                infoRow.setOrientation(LinearLayout.HORIZONTAL);
                infoRow.setGravity(Gravity.TOP);
                infoRow.setPadding(dp(12), dp(10), dp(4), dp(2));

                h.avatar = new ImageView(host);
                int avSz = dp(36);
                LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(avSz, avSz);
                avLp.setMargins(0, dp(2), dp(11), 0);
                h.avatar.setBackground(round("#2A2A2A", 18, null));
                h.avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
                infoRow.addView(h.avatar, avLp);

                LinearLayout meta = new LinearLayout(host);
                meta.setOrientation(LinearLayout.VERTICAL);
                meta.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                h.title = new TextView(host);
                h.title.setTextColor(TXT);
                h.title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
                h.title.setMaxLines(2);
                h.title.setEllipsize(TextUtils.TruncateAt.END);
                meta.addView(h.title);

                h.stats = new TextView(host);
                h.stats.setTextColor(MUTED);
                h.stats.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                h.stats.setMaxLines(2);
                h.stats.setPadding(0, dp(2), 0, 0);
                meta.addView(h.stats);
                infoRow.addView(meta);

                h.more = new TextView(host);
                h.more.setText("⋮");
                h.more.setTextColor(MUTED);
                h.more.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
                h.more.setPadding(dp(10), 0, dp(8), dp(10));
                infoRow.addView(h.more);
                card.addView(infoRow);

                h.badgeScroll = new HorizontalScrollView(host);
                h.badgeScroll.setHorizontalScrollBarEnabled(false);
                h.badges = new LinearLayout(host);
                h.badges.setOrientation(LinearLayout.HORIZONTAL);
                h.badges.setPadding(dp(59), dp(3), dp(12), 0);
                h.badgeScroll.addView(h.badges);
                card.addView(h.badgeScroll);

                h.snippet = new TextView(host);
                h.snippet.setTextColor(Color.parseColor("#C8E6FF"));
                h.snippet.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                h.snippet.setMaxLines(2);
                h.snippet.setEllipsize(TextUtils.TruncateAt.END);
                h.snippet.setBackground(round("#122333", 6, "#234260"));
                h.snippet.setPadding(dp(8), dp(5), dp(8), dp(5));
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                slp.setMargins(dp(59), dp(5), dp(12), 0);
                card.addView(h.snippet, slp);

                convertView = card;
                convertView.setTag(h);
            } else {
                h = (VH) convertView.getTag();
            }

            loadImage(v.thumbnailUrl, h.thumb, false);
            if (v.channelAvatarUrl != null && !v.channelAvatarUrl.isEmpty()) {
                h.avatar.setVisibility(View.VISIBLE);
                loadImage(v.channelAvatarUrl, h.avatar, true);
            } else {
                h.avatar.setImageDrawable(null);
                h.avatar.setVisibility(View.VISIBLE);
            }

            String badgeTxt = v.isLive ? "LIVE" : v.isUpcoming ? "UPCOMING"
                    : ("short".equals(v.kind) || v.isShortsHeuristic) ? "SHORT " + v.durationText
                    : v.durationText;
            if (!badgeTxt.trim().isEmpty()) {
                h.dur.setVisibility(View.VISIBLE);
                h.dur.setText(badgeTxt.trim());
                h.dur.setBackground(round(v.isLive ? "#E0FF2D2D" : "#CC000000", 5, null));
            } else {
                h.dur.setVisibility(View.GONE);
            }

            boolean viewed = v.id != null && sSessionViewed.contains(v.id);
            h.title.setText(v.title);
            h.title.setTextColor(viewed ? Color.parseColor("#9A9A9A") : TXT);
            StringBuilder stats = new StringBuilder();
            if (viewed) stats.append("Viewed • ");
            if (!v.channelName.isEmpty()) stats.append(v.channelName);
            if (v.verified) stats.append(" ✓");
            if (v.viewCount >= 0) {
                if (stats.length() > 0) stats.append(" • ");
                stats.append(VideoItem.formatCount(v.viewCount)).append(" views");
            }
            if (v.exactTimestamp && v.publishEpochMs > 0) {
                if (stats.length() > 0) stats.append(" • ");
                stats.append(new SimpleDateFormat("MMM d, yyyy HH:mm", Locale.US).format(new Date(v.publishEpochMs)));
            } else if (!v.publishedText.isEmpty()) {
                if (stats.length() > 0) stats.append(" • ");
                stats.append(v.publishedText);
            }
            h.stats.setText(stats.toString());

            h.more.setOnClickListener(btn -> showItemMenu(btn, v));

            h.badges.removeAllViews();
            if (v.has4K) addTinyBadge(h.badges, "4K", "#2A2A2A", "#E5E5E5");
            if (v.isCreativeCommons) addTinyBadge(h.badges, "CC-BY", "#1C2E21", "#6EE7A0");
            if (v.hasCC) addTinyBadge(h.badges, "CC", "#2A2A2A", "#DDDDDD");
            if (v.outlierScore >= 1.5) addTinyBadge(h.badges, String.format(Locale.US, "%.1f× outlier", v.outlierScore), "#361926", "#FF7AA8");
            for (int i = 0; i < Math.min(3, v.matchReasons.size()); i++) {
                addTinyBadge(h.badges, v.matchReasons.get(i), "#182D42", "#7CCBFF");
            }
            h.badgeScroll.setVisibility(h.badges.getChildCount() > 0 ? View.VISIBLE : View.GONE);

            if (!v.highlightSnippet.isEmpty()) {
                h.snippet.setVisibility(View.VISIBLE);
                h.snippet.setText(v.highlightSnippet);
            } else {
                h.snippet.setVisibility(View.GONE);
            }

            convertView.setOnClickListener(x -> playInRevanced(v.getWatchUrl(), v.id));
            return convertView;
        }
    }

    private void showItemMenu(View anchor, VideoItem v) {
        PopupMenu m = new PopupMenu(host, anchor);
        m.getMenu().add(0, 1, 1, v.jumpToSec > 0
                ? "Play at " + VideoItem.formatDuration(v.jumpToSec)
                : "Play video");
        if (!v.channelId.isEmpty()) m.getMenu().add(0, 2, 2, "Go to channel");
        m.getMenu().add(0, 3, 3, "Don't recommend: " + v.channelName);
        m.getMenu().add(0, 4, 4, "Copy link");
        m.getMenu().add(0, 5, 5, "Copy yt-dlp");
        if (!v.seoTags.isEmpty()) m.getMenu().add(0, 6, 6, "Video SEO tags (" + v.seoTags.size() + ")");
        if (!v.chapters.isEmpty()) m.getMenu().add(0, 7, 7, "Chapters (" + v.chapters.size() + ")");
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

    private void loadImage(String url, ImageView iv, boolean circular) {
        String key = (circular ? "c:" : "t:") + url;
        iv.setTag(key);
        iv.setImageDrawable(null);
        if (url == null || url.isEmpty()) return;
        Bitmap cached = thumbCache.get(key);
        if (cached != null) { iv.setImageBitmap(cached); return; }
        thumbExec.execute(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(6000);
                c.setReadTimeout(6000);
                try (InputStream is = c.getInputStream()) {
                    Bitmap bm = BitmapFactory.decodeStream(is);
                    if (bm != null) {
                        Bitmap out = circular ? toCircle(bm) : bm;
                        thumbCache.put(key, out);
                        mainHandler.post(() -> {
                            if (key.equals(iv.getTag())) iv.setImageBitmap(out);
                        });
                    }
                }
            } catch (Exception ignored) {}
        });
    }

    private static Bitmap toCircle(Bitmap src) {
        int size = Math.min(src.getWidth(), src.getHeight());
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setShader(new BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        float r = size / 2f;
        canvas.drawCircle(r, r, r, paint);
        return out;
    }

    private void addTinyBadge(LinearLayout row, String txt, String bg, String fg) {
        TextView b = new TextView(host);
        b.setText(txt);
        b.setTextColor(Color.parseColor(fg));
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(round(bg, 4, null));
        b.setPadding(dp(6), dp(2), dp(6), dp(2));
        row.addView(b);
        row.addView(space(5));
    }

    private TextView makeIconBtn(String text, int sp) {
        TextView tv = new TextView(host);
        tv.setText(text);
        tv.setTextColor(TXT);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(8), dp(6), dp(8), dp(6));
        return tv;
    }

    private TextView makeChip(String text, String bgHex, String fgHex) {
        TextView tv = new TextView(host);
        tv.setText(text);
        tv.setTextColor(Color.parseColor(fgHex));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setBackground(round(bgHex, 8, null));
        tv.setPadding(dp(12), dp(6), dp(12), dp(6));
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
