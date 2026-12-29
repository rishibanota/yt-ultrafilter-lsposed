package io.ultrafilter.yt;

import android.app.Activity;
import android.app.DatePickerDialog;
import android.app.Dialog;
import android.app.TimePickerDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.Calendar;
import java.util.Locale;

/**
 * YT UltraFilter v2.0 — Classic Xposed API 82 (LSPosed v1.8.6 compatible).
 *
 * 100% IN-PROCESS INTEGRATION inside app.revanced.android.youtube:
 * 1. Hooks Dialog.show() -> detects YouTube's ORIGINAL "Search filters" popup
 *    (spinner_0..3, apply, cancel) and injects an "Ω Ultra Filters" section directly inside it!
 * 2. Reads YouTube's live query (#search_query) + native dropdown/chip selections on Apply.
 * 3. If NO Ultra filters are set -> runs YouTube's native Apply untouched.
 *    If ANY Ultra filter is set -> opens UltraResultsOverlay IN-PROCESS right on top of YouTube!
 *    Zero floating pill (off by default), zero app switching!
 * 4. Also intercepts Ultra DSL typed directly into YouTube's search bar -> in-process overlay.
 */
public class MainHook implements IXposedHookLoadPackage {

    public static final String MODULE_PKG = "io.ultrafilter.yt";
    public static final String TARGET_RV = "app.revanced.android.youtube";
    public static final String TARGET_RVX = "app.rvx.android.youtube";
    public static final String TARGET_STOCK = "com.google.android.youtube";
    public static final String ACTION_OPEN = "io.ultrafilter.yt.OPEN";
    public static final String EXTRA_QUERY = "extra_query";
    public static final String EXTRA_PRESET = "extra_preset";
    public static final String EXTRA_AUTO_RUN = "extra_auto_run";

    private static final String INJECT_TAG = "yt_uf_dialog_injected_v2";
    private static final String PILL_TAG = "yt_ultrafilter_pill_v2";
    private static final String RETURN_CHIP_TAG = "yt_uf_return_chip_v24";

    private static volatile String sLastCapturedQuery = "";
    private static volatile WeakReference<Activity> sCurrentActivity = new WeakReference<>(null);
    private static volatile Handler sMain = null;

    private static Handler getMain() {
        Handler h = sMain;
        if (h == null) {
            h = new Handler(Looper.getMainLooper());
            sMain = h;
        }
        return h;
    }

    private static boolean isSupportedPackage(String pkg) {
        return TARGET_RV.equals(pkg) || TARGET_RVX.equals(pkg) || TARGET_STOCK.equals(pkg);
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!isSupportedPackage(lpparam.packageName)) {
            return;
        }
        XposedBridge.log("[YT-UltraFilter v2.2] Headless hook active in " + lpparam.packageName);

        try {
            hookActivityLifecycle(lpparam.classLoader);
        } catch (Throwable t) {
            XposedBridge.log("[YT-UltraFilter v2.1] Activity hook error: " + t);
        }

        try {
            hookSearchFilterDialog();
        } catch (Throwable t) {
            XposedBridge.log("[YT-UltraFilter v2.1] Dialog hook error: " + t);
        }

        try {
            hookSearchSubmission();
        } catch (Throwable t) {
            XposedBridge.log("[YT-UltraFilter v2.1] Search intercept error: " + t);
        }
    }

    private void hookActivityLifecycle(ClassLoader cl) {
        // Track InternalMainActivity / MainActivity safely
        XposedHelpers.findAndHookMethod(Activity.class, "onResume", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    Activity act = (Activity) param.thisObject;
                    String cn = act.getClass().getName();
                    if (cn.contains("MainActivity") || cn.contains("WatchWhileActivity")) {
                        sCurrentActivity = new WeakReference<>(act);
                        captureQueryFromIntent(act.getIntent());
                        // Floating pill is OFF by default in v2.0! Only show if user turned it on.
                        Store st = new Store(act);
                        syncPillVisibility(act, st.isPillEnabled());
                        // Show temporary "↩ Results" chip ONLY when returning from a video opened via Ultra Filters!
                        syncReturnChip(act, UltraResultsOverlay.shouldShowReturnChip());
                    }
                } catch (Throwable ignored) {}
            }
        });

        XposedHelpers.findAndHookMethod(Activity.class, "onNewIntent", Intent.class, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    captureQueryFromIntent((Intent) param.args[0]);
                } catch (Throwable ignored) {}
            }
        });
    }

    /**
     * CORE v2.0 MAGIC: Hooks android.app.Dialog.show() to detect YouTube's ORIGINAL
     * `search_results_innertube_filter_dialog` and inject our Ultra Filters UI directly inside it!
     */
    private void hookSearchFilterDialog() {
        XposedHelpers.findAndHookMethod(Dialog.class, "show", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    final Dialog dlg = (Dialog) param.thisObject;
                    if (dlg == null || dlg.getWindow() == null) return;
                    final View decor = dlg.getWindow().getDecorView();
                    if (decor == null) return;
                    // Run next frame so Dialog's inflated child views are fully laid out
                    decor.post(() -> {
                        try {
                            tryInjectIntoFilterDialog(dlg, decor);
                        } catch (Throwable t) {
                            XposedBridge.log("[YT-UltraFilter v2] Inject error: " + t);
                        }
                    });
                } catch (Throwable t) {
                    XposedBridge.log("[YT-UltraFilter v2] Dialog.show error: " + t);
                }
            }
        });
    }

    private void tryInjectIntoFilterDialog(Dialog dlg, View decor) {
        if (decor.findViewWithTag(INJECT_TAG) != null) return;
        Context ctx = dlg.getContext();
        if (ctx == null) return;
        String pkg = ctx.getPackageName();
        if (!isSupportedPackage(pkg)) return;

        int idSp0 = resId(ctx, "spinner_0");
        int idSp1 = resId(ctx, "spinner_1");
        int idSp2 = resId(ctx, "spinner_2");
        int idSp3 = resId(ctx, "spinner_3");
        int idApply = resId(ctx, "apply");
        int idCancel = resId(ctx, "cancel");

        if (idSp0 == 0 || idApply == 0 || idCancel == 0) return;

        final View sp0 = decor.findViewById(idSp0);
        final View sp1 = idSp1 != 0 ? decor.findViewById(idSp1) : null;
        final View sp2 = idSp2 != 0 ? decor.findViewById(idSp2) : null;
        final View sp3 = idSp3 != 0 ? decor.findViewById(idSp3) : null;
        final View applyBtn = decor.findViewById(idApply);
        final View cancelBtn = decor.findViewById(idCancel);

        // Exact signature of YouTube's original Search filters dialog!
        if (sp0 == null || applyBtn == null || cancelBtn == null) return;

        final Activity hostAct = resolveActivity(ctx);
        if (hostAct == null || hostAct.isFinishing()) return;

        // Read live query directly from YouTube's toolbar (#search_query)
        String liveQuery = readLiveYoutubeQuery(hostAct);
        if (!liveQuery.isEmpty()) sLastCapturedQuery = liveQuery;

        final Store store = new Store(hostAct);
        final FilterSpec[] draftHolder = {new FilterSpec()};
        draftHolder[0].query = sLastCapturedQuery;
        final boolean[] ultraTouched = {false};

        // Find the scrollable content container inside the original popup
        LinearLayout contentHost = findContentLinearLayout(sp0);
        if (contentHost == null) {
            XposedBridge.log("[YT-UltraFilter v2] Could not find content LinearLayout in filter dialog");
            return;
        }

        XposedBridge.log("[YT-UltraFilter v2] Injecting inside original Search filters dialog! query=" + sLastCapturedQuery);

        // ---- Build embedded Ω Ultra Filters card ----
        LinearLayout card = new LinearLayout(hostAct);
        card.setTag(INJECT_TAG);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundRect(hostAct, "#1A1A1A", 12, "#383838", 1));
        card.setPadding(dp(hostAct, 11), dp(hostAct, 10), dp(hostAct, 11), dp(hostAct, 10));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(dp(hostAct, 10), dp(hostAct, 12), dp(hostAct, 10), dp(hostAct, 6));

        // Card header row
        LinearLayout hdr = new LinearLayout(hostAct);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView hdrTitle = new TextView(hostAct);
        hdrTitle.setText("Ω  Ultra Filters");
        hdrTitle.setTextColor(Color.parseColor("#FF5252"));
        hdrTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        hdrTitle.setTypeface(Typeface.DEFAULT_BOLD);
        hdr.addView(hdrTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView statusBadge = new TextView(hostAct);
        statusBadge.setText("All 28 Ready");
        statusBadge.setTextColor(Color.parseColor("#8CD0FF"));
        statusBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        statusBadge.setBackground(roundRect(hostAct, "#18334E", 10, "#2D5A88", 0.7f));
        statusBadge.setPadding(dp(hostAct, 8), dp(hostAct, 2), dp(hostAct, 8), dp(hostAct, 2));
        hdr.addView(statusBadge);
        card.addView(hdr);

        // One-tap Resume banner if user has saved results/scroll position from before!
        if (UltraResultsOverlay.hasSavedState()) {
            TextView resumeBtn = makeSmallChip(hostAct,
                    "↩ Resume Last Results (" + UltraResultsOverlay.getSavedCount() + " videos, exact scroll)",
                    "#1F3B5C", "#8CD0FF");
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.setMargins(0, dp(hostAct, 8), 0, dp(hostAct, 2));
            resumeBtn.setOnClickListener(v -> {
                try { dlg.dismiss(); } catch (Throwable ignored) {}
                UltraResultsOverlay.resumeSaved(hostAct);
            });
            card.addView(resumeBtn, rlp);
        }

        // Quick Mode / Lens pills row
        HorizontalScrollView lensScroll = new HorizontalScrollView(hostAct);
        lensScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout lensRow = new LinearLayout(hostAct);
        lensRow.setOrientation(LinearLayout.HORIZONTAL);
        lensRow.setPadding(0, dp(hostAct, 8), 0, dp(hostAct, 6));
        String[] quickLabels = {"Videos Only", "Shorts Only", "Deep Tutorials", "Breaking <6h", "Hidden Gems", "Outlier Viral 3x", "Has GitHub Link", "4K CC"};
        String[] quickKeys = {"Videos Only", "Shorts Only", "Deep Tutorials", "Breaking <6h", "Hidden Gems", "Outlier Viral 3x", "Has GitHub Link", "4K Creative Commons"};
        final TextView[] qBtns = new TextView[quickLabels.length];
        for (int i = 0; i < quickLabels.length; i++) {
            final int idx = i;
            TextView b = makeSmallChip(hostAct, quickLabels[i], "#282828", "#EEEEEE");
            b.setOnClickListener(v -> {
                for (FilterSpec p : FilterSpec.builtInPresets()) {
                    if (p.presetName.equalsIgnoreCase(quickKeys[idx])) {
                        FilterSpec chosen = p.copy();
                        chosen.query = sLastCapturedQuery;
                        draftHolder[0] = chosen;
                        ultraTouched[0] = true;
                        for (int j = 0; j < qBtns.length; j++) {
                            styleSmallChip(hostAct, qBtns[j], j == idx ? "#FF3B30" : "#282828", "#FFFFFF");
                        }
                        statusBadge.setText("Lens: " + quickLabels[idx]);
                        break;
                    }
                }
            });
            qBtns[i] = b;
            lensRow.addView(b);
            lensRow.addView(space(hostAct, 5));
        }
        lensScroll.addView(lensRow);
        card.addView(lensScroll);

        // Inline ultra-fast fields right inside the original popup!
        final EditText etTitle = addMiniInput(hostAct, card, "Must be in Title", "e.g. benchmark, tutorial");
        final EditText etDesc = addMiniInput(hostAct, card, "Must be in FULL Description (Deep Scan)", "e.g. github.com, source code");
        final EditText etHash = addMiniInput(hostAct, card, "#Hashtags (all required)", "e.g. #rust, #linux");
        final EditText etExcl = addMiniInput(hostAct, card, "Exclude words (-word)", "e.g. reaction compilation ai shorts");

        // One-tap quick date interval pills right inside YouTube's popup!
        HorizontalScrollView dtScroll = new HorizontalScrollView(hostAct);
        dtScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout dtRow = new LinearLayout(hostAct);
        dtRow.setOrientation(LinearLayout.HORIZONTAL);
        dtRow.setPadding(0, dp(hostAct, 6), 0, dp(hostAct, 2));
        String[] dtLabels = {"1h", "6h", "24h", "3d", "7d", "14d", "30d", "90d", "1y"};
        final TextView[] dtBtns = new TextView[dtLabels.length];
        for (int i = 0; i < dtLabels.length; i++) {
            final int idx = i;
            final String lbl = dtLabels[i];
            TextView b = makeSmallChip(hostAct, lbl, "#252525", "#C8E6FF");
            b.setOnClickListener(v -> {
                int mins = QueryDslParser.parseAgeMinutes(lbl);
                draftHolder[0].lastMinutes = mins;
                ultraTouched[0] = true;
                for (int j = 0; j < dtBtns.length; j++) {
                    styleSmallChip(hostAct, dtBtns[j], j == idx ? "#1D4E89" : "#252525", j == idx ? "#FFFFFF" : "#C8E6FF");
                }
                statusBadge.setText("Past " + lbl);
            });
            dtBtns[i] = b;
            dtRow.addView(b);
            dtRow.addView(space(hostAct, 4));
        }
        dtScroll.addView(dtRow);
        card.addView(dtScroll);

        // Inline Date After / Before pickers
        LinearLayout dateRow = new LinearLayout(hostAct);
        dateRow.setOrientation(LinearLayout.HORIZONTAL);
        dateRow.setPadding(0, dp(hostAct, 6), 0, dp(hostAct, 2));
        final TextView btnAfter = makeSmallChip(hostAct, "After: Any", "#252525", "#C8E6FF");
        final TextView btnBefore = makeSmallChip(hostAct, "Before: Any", "#252525", "#C8E6FF");
        btnAfter.setOnClickListener(v -> pickDateTime(hostAct, draftHolder[0].afterEpochMs, ms -> {
            draftHolder[0].afterEpochMs = ms;
            ultraTouched[0] = true;
            btnAfter.setText("After: " + QueryDslParser.formatIsoShort(ms));
            statusBadge.setText("Custom Date Set");
        }));
        btnBefore.setOnClickListener(v -> pickDateTime(hostAct, draftHolder[0].beforeEpochMs, ms -> {
            draftHolder[0].beforeEpochMs = ms;
            ultraTouched[0] = true;
            btnBefore.setText("Before: " + QueryDslParser.formatIsoShort(ms));
            statusBadge.setText("Custom Date Set");
        }));
        dateRow.addView(btnAfter, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        dateRow.addView(space(hostAct, 6));
        dateRow.addView(btnBefore, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(dateRow);

        // Inline Min/Max Duration + Min/Max Views
        LinearLayout numRow = new LinearLayout(hostAct);
        numRow.setOrientation(LinearLayout.HORIZONTAL);
        numRow.setPadding(0, dp(hostAct, 5), 0, dp(hostAct, 2));
        final EditText etMinDur = makeInlineBox(hostAct, "Min dur (5m)");
        final EditText etMaxDur = makeInlineBox(hostAct, "Max dur (40m)");
        final EditText etMinViews = makeInlineBox(hostAct, "Min views (1k)");
        final EditText etMaxViews = makeInlineBox(hostAct, "Max views (50k)");
        numRow.addView(etMinDur, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        numRow.addView(space(hostAct, 4));
        numRow.addView(etMaxDur, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(numRow);

        LinearLayout vRow = new LinearLayout(hostAct);
        vRow.setOrientation(LinearLayout.HORIZONTAL);
        vRow.setPadding(0, dp(hostAct, 4), 0, dp(hostAct, 6));
        vRow.addView(etMinViews, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        vRow.addView(space(hostAct, 4));
        vRow.addView(etMaxViews, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(vRow);

        // Open Full 6-tab 28-Filter Builder button right inside YouTube!
        LinearLayout bottomRow = new LinearLayout(hostAct);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView btnAll28 = makeSmallChip(hostAct, "All 28 Filters (Tags, Captions, Outlier, Regex)…", "#1D4E89", "#FFFFFF");
        btnAll28.setOnClickListener(v -> {
            // Merge current native YT selections + inline fields first
            FilterSpec merged = draftHolder[0].copy();
            readNativeSelectionsInto(merged, decor, sp0, sp1, sp2, sp3);
            readInlineInputsInto(merged, etTitle, etDesc, etHash, etExcl, etMinDur, etMaxDur, etMinViews, etMaxViews);
            merged.query = !readLiveYoutubeQuery(hostAct).isEmpty() ? readLiveYoutubeQuery(hostAct) : sLastCapturedQuery;
            FilterDialog.show(hostAct, merged, store, (spec, triggerSearch) -> {
                draftHolder[0] = spec;
                ultraTouched[0] = true;
                int c = spec.countActiveFilters();
                statusBadge.setText(c + " Ultra Active");
                if (triggerSearch) {
                    try { dlg.dismiss(); } catch (Throwable ignored) {}
                    UltraResultsOverlay.show(hostAct, spec, true);
                }
            });
        });
        bottomRow.addView(btnAll28, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(bottomRow);

        // Hint note
        TextView hint = new TextView(hostAct);
        hint.setText("Leave Ultra empty to use normal YouTube Apply • Fill any Ultra field to stay in-app with Deep Scan");
        hint.setTextColor(Color.parseColor("#8A8A8A"));
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        hint.setPadding(dp(hostAct, 2), dp(hostAct, 5), dp(hostAct, 2), 0);
        card.addView(hint);

        contentHost.addView(card, clp);

        // ---- Wrap YouTube's original Apply button listener cleanly ----
        final View.OnClickListener originalApply = getExistingClickListener(applyBtn);
        applyBtn.setOnClickListener(v -> {
            try {
                FilterSpec spec = draftHolder[0].copy();
                readInlineInputsInto(spec, etTitle, etDesc, etHash, etExcl, etMinDur, etMaxDur, etMinViews, etMaxViews);
                boolean hasInlineUltra = !etTitle.getText().toString().trim().isEmpty()
                        || !etDesc.getText().toString().trim().isEmpty()
                        || !etHash.getText().toString().trim().isEmpty()
                        || !etExcl.getText().toString().trim().isEmpty()
                        || !etMinDur.getText().toString().trim().isEmpty()
                        || !etMaxDur.getText().toString().trim().isEmpty()
                        || !etMinViews.getText().toString().trim().isEmpty()
                        || !etMaxViews.getText().toString().trim().isEmpty();

                if (!ultraTouched[0] && !hasInlineUltra) {
                    // Normal YouTube filter! Pass right through to original listener untouched.
                    if (originalApply != null) originalApply.onClick(v);
                    return;
                }

                // Merge YouTube's own native dropdown/feature chip selections too!
                readNativeSelectionsInto(spec, decor, sp0, sp1, sp2, sp3);
                String liveQ = readLiveYoutubeQuery(hostAct);
                if (!liveQ.isEmpty()) spec.query = liveQ;
                if (spec.query.trim().isEmpty()) {
                    spec.query = sLastCapturedQuery;
                }
                if (spec.query.trim().isEmpty()) {
                    Toast.makeText(hostAct, "Search something first, then tap Apply!", Toast.LENGTH_SHORT).show();
                }

                try { dlg.dismiss(); } catch (Throwable ignored) {}
                UltraResultsOverlay.show(hostAct, spec, !spec.query.trim().isEmpty());
            } catch (Throwable t) {
                XposedBridge.log("[YT-UltraFilter v2] Apply intercept error: " + t);
                if (originalApply != null) originalApply.onClick(v);
            }
        });
    }

    /** Copy user's selections from YouTube's native Type/Duration/Upload date/Prioritize/Features chips. */
    private void readNativeSelectionsInto(FilterSpec spec, View decor, View sp0, View sp1, View sp2, View sp3) {
        String type = readSpinnerText(sp0).toLowerCase(Locale.ROOT);
        if (type.contains("video")) spec.contentType = FilterSpec.TYPE_VIDEO;
        else if (type.contains("short")) spec.contentType = FilterSpec.TYPE_SHORT;
        else if (type.contains("channel")) spec.contentType = FilterSpec.TYPE_CHANNEL;
        else if (type.contains("playlist")) spec.contentType = FilterSpec.TYPE_PLAYLIST;

        String dur = readSpinnerText(sp1).toLowerCase(Locale.ROOT);
        if (spec.minDurationSec < 0 && spec.maxDurationSec < 0) {
            if (dur.contains("under 4") || dur.contains("< 4") || dur.contains("short")) {
                spec.maxDurationSec = 240;
            } else if (dur.contains("4 - 20") || dur.contains("4–20") || dur.contains("medium")) {
                spec.minDurationSec = 240;
                spec.maxDurationSec = 1200;
            } else if (dur.contains("over 20") || dur.contains("> 20") || dur.contains("long")) {
                spec.minDurationSec = 1200;
            }
        }

        String date = readSpinnerText(sp2).toLowerCase(Locale.ROOT);
        if (spec.lastMinutes == 0 && spec.afterEpochMs < 0) {
            if (date.contains("hour")) spec.lastMinutes = 60;
            else if (date.contains("today") || date.contains("24")) spec.lastMinutes = 24 * 60;
            else if (date.contains("week")) spec.lastMinutes = 7 * 24 * 60;
            else if (date.contains("month")) spec.lastMinutes = 30 * 24 * 60;
            else if (date.contains("year")) spec.lastMinutes = 365 * 24 * 60;
        }

        String sort = readSpinnerText(sp3).toLowerCase(Locale.ROOT);
        if (FilterSpec.SORT_RELEVANCE.equals(spec.sortBy)) {
            if (sort.contains("upload") || sort.contains("date")) spec.sortBy = FilterSpec.SORT_NEWEST;
            else if (sort.contains("view") || sort.contains("popular")) spec.sortBy = FilterSpec.SORT_VIEWS_DESC;
        }

        // Check selected Feature chips recursively
        scanSelectedFeatureChips(decor, spec);
    }

    private void scanSelectedFeatureChips(View v, FilterSpec spec) {
        if (v == null) return;
        if (v instanceof TextView && (v.isSelected() || v.isActivated())) {
            String t = ((TextView) v).getText() != null ? ((TextView) v).getText().toString().toLowerCase(Locale.ROOT) : "";
            if (t.equals("live")) spec.contentType = FilterSpec.TYPE_LIVE;
            else if (t.equals("4k")) spec.feat4K = true;
            else if (t.equals("hd")) spec.featHD = true;
            else if (t.equals("hdr")) spec.featHDR = true;
            else if (t.contains("subtitle") || t.equals("cc")) spec.featCC = true;
            else if (t.contains("creative commons")) spec.featCreativeCommons = true;
            else if (t.contains("360")) spec.feat360 = true;
            else if (t.contains("vr180")) spec.featVR180 = true;
            else if (t.equals("3d")) spec.feat3D = true;
            else if (t.contains("location")) spec.featLocation = true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                scanSelectedFeatureChips(vg.getChildAt(i), spec);
            }
        }
    }

    private void readInlineInputsInto(FilterSpec spec,
                                      EditText etTitle, EditText etDesc, EditText etHash, EditText etExcl,
                                      EditText etMinDur, EditText etMaxDur, EditText etMinViews, EditText etMaxViews) {
        String t = etTitle.getText().toString().trim();
        if (!t.isEmpty()) spec.titleMust = t;
        String d = etDesc.getText().toString().trim();
        if (!d.isEmpty()) spec.descMust = d;
        String h = etHash.getText().toString().trim();
        if (!h.isEmpty()) spec.hashtagsMust = h;
        String e = etExcl.getText().toString().trim();
        if (!e.isEmpty()) spec.excludeWords = e;
        String md = etMinDur.getText().toString().trim();
        if (!md.isEmpty()) spec.minDurationSec = (int) QueryDslParser.parseDurationSeconds(md);
        String xd = etMaxDur.getText().toString().trim();
        if (!xd.isEmpty()) spec.maxDurationSec = (int) QueryDslParser.parseDurationSeconds(xd);
        String mv = etMinViews.getText().toString().trim();
        if (!mv.isEmpty()) spec.minViews = QueryDslParser.parseHumanCount(mv);
        String xv = etMaxViews.getText().toString().trim();
        if (!xv.isEmpty()) spec.maxViews = QueryDslParser.parseHumanCount(xv);
    }

    /** Intercept Ultra DSL operators typed directly in YouTube's search bar -> IN-PROCESS overlay! */
    private void hookSearchSubmission() {
        XposedHelpers.findAndHookMethod(TextView.class, "onEditorAction", int.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    if (!(param.thisObject instanceof EditText)) return;
                    EditText et = (EditText) param.thisObject;
                    CharSequence cs = et.getText();
                    if (cs == null) return;
                    String q = cs.toString().trim();
                    if (q.isEmpty() || q.length() > 300) return;

                    sLastCapturedQuery = q;
                    if (QueryDslParser.containsUltraOperators(q)) {
                        Activity act = sCurrentActivity.get();
                        if (act != null && !act.isFinishing()) {
                            FilterSpec parsed = QueryDslParser.parseInto(q, new FilterSpec());
                            getMain().post(() -> UltraResultsOverlay.show(act, parsed, true));
                            param.setResult(Boolean.TRUE);
                        }
                    }
                } catch (Throwable ignored) {}
            }
        });
    }

    /** Optional floating Ω pill (OFF by default in v2.0; user can toggle it back on from ⋮ menu). */
    public static void syncPillVisibility(Activity act, boolean show) {
        if (act == null || act.isFinishing() || act.getWindow() == null) return;
        ViewGroup decor = (ViewGroup) act.getWindow().getDecorView();
        View existing = decor.findViewWithTag(PILL_TAG);
        if (!show) {
            if (existing != null) decor.removeView(existing);
            return;
        }
        if (existing != null) {
            existing.bringToFront();
            existing.setVisibility(View.VISIBLE);
            return;
        }
        TextView pill = new TextView(act);
        pill.setTag(PILL_TAG);
        pill.setText("Ω");
        pill.setTextColor(Color.WHITE);
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        pill.setTypeface(Typeface.DEFAULT_BOLD);
        pill.setGravity(Gravity.CENTER);
        pill.setElevation(dp(act, 8));
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(Color.parseColor("#E6FF2D2D"));
        bg.setStroke(dp(act, 1.5f), Color.parseColor("#88FFFFFF"));
        pill.setBackground(bg);

        int size = dp(act, 42);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size);
        lp.gravity = Gravity.TOP | Gravity.START;
        pill.setLayoutParams(lp);
        pill.setX(act.getResources().getDisplayMetrics().widthPixels - size - dp(act, 10));
        pill.setY(act.getResources().getDisplayMetrics().heightPixels * 0.62f);

        final float[] dX = new float[1], dY = new float[1], sX = new float[1], sY = new float[1];
        final boolean[] moved = new boolean[1];
        pill.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    dX[0] = v.getX() - e.getRawX(); dY[0] = v.getY() - e.getRawY();
                    sX[0] = e.getRawX(); sY[0] = e.getRawY(); moved[0] = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (Math.abs(e.getRawX() - sX[0]) > dp(act, 8) || Math.abs(e.getRawY() - sY[0]) > dp(act, 8)) moved[0] = true;
                    if (moved[0]) { v.setX(e.getRawX() + dX[0]); v.setY(e.getRawY() + dY[0]); }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!moved[0]) {
                        FilterSpec spec = new FilterSpec();
                        String q = readLiveYoutubeQuery(act);
                        spec.query = !q.isEmpty() ? q : sLastCapturedQuery;
                        UltraResultsOverlay.show(act, spec, false);
                    }
                    return true;
            }
            return false;
        });
        decor.addView(pill);
    }

    /**
     * Compact temporary "↩ Results (N)  ×" return pill shown ONLY while watching
     * a video opened from Ultra Filters — tapping it restores the EXACT filter,
     * infinite-loaded videos, and pixel scroll position instantaneously!
     */
    public static void syncReturnChip(Activity act, boolean show) {
        if (act == null || act.isFinishing() || act.getWindow() == null) return;
        final ViewGroup decor = (ViewGroup) act.getWindow().getDecorView();
        decor.post(() -> {
            try {
                View existing = decor.findViewWithTag(RETURN_CHIP_TAG);
                if (!show || !UltraResultsOverlay.shouldShowReturnChip()) {
                    if (existing != null) decor.removeView(existing);
                    return;
                }
                if (existing != null) {
                    TextView label = existing.findViewWithTag("ret_lbl");
                    if (label != null) label.setText("↩ Results (" + UltraResultsOverlay.getSavedCount() + ")");
                    existing.bringToFront();
                    existing.setVisibility(View.VISIBLE);
                    return;
                }

                LinearLayout chip = new LinearLayout(act);
                chip.setTag(RETURN_CHIP_TAG);
                chip.setOrientation(LinearLayout.HORIZONTAL);
                chip.setGravity(Gravity.CENTER_VERTICAL);
                chip.setElevation(dp(act, 10));
                chip.setBackground(roundRect(act, "#E61F3B5C", 20, "#993EA6FF", 1f));
                chip.setPadding(dp(act, 12), dp(act, 7), dp(act, 8), dp(act, 7));

                TextView lbl = new TextView(act);
                lbl.setTag("ret_lbl");
                lbl.setText("↩ Results (" + UltraResultsOverlay.getSavedCount() + ")");
                lbl.setTextColor(Color.WHITE);
                lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                lbl.setTypeface(Typeface.DEFAULT_BOLD);
                chip.addView(lbl);

                TextView close = new TextView(act);
                close.setText("  ×");
                close.setTextColor(Color.parseColor("#B0D8FF"));
                close.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
                close.setTypeface(Typeface.DEFAULT_BOLD);
                close.setPadding(dp(act, 4), 0, dp(act, 4), 0);
                close.setOnClickListener(v -> {
                    UltraResultsOverlay.dismissReturnChip();
                    decor.removeView(chip);
                });
                chip.addView(close);

                lbl.setOnClickListener(v -> UltraResultsOverlay.resumeSaved(act));

                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.gravity = Gravity.BOTTOM | Gravity.START;
                lp.setMargins(dp(act, 14), 0, 0, dp(act, 76));
                decor.addView(chip, lp);
            } catch (Throwable ignored) {}
        });
    }

    // ---- Reflection & layout helpers ----

    private static String readLiveYoutubeQuery(Activity act) {
        if (act == null || act.getWindow() == null) return "";
        try {
            int idSq = resId(act, "search_query");
            if (idSq != 0) {
                View v = act.findViewById(idSq);
                if (v instanceof TextView) {
                    CharSequence cs = ((TextView) v).getText();
                    if (cs != null && !cs.toString().trim().isEmpty()) {
                        return cs.toString().trim();
                    }
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static LinearLayout findContentLinearLayout(View sp0) {
        ViewParent p = sp0.getParent();
        LinearLayout best = null;
        while (p instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) p;
            if (vg instanceof LinearLayout && ((LinearLayout) vg).getOrientation() == LinearLayout.VERTICAL) {
                best = (LinearLayout) vg;
            }
            if (vg instanceof ScrollView) {
                if (best != null) return best;
                if (vg.getChildCount() > 0 && vg.getChildAt(0) instanceof LinearLayout) {
                    return (LinearLayout) vg.getChildAt(0);
                }
            }
            p = vg.getParent();
        }
        return best;
    }

    private static String readSpinnerText(View sp) {
        if (sp == null) return "";
        try {
            if (sp instanceof Spinner) {
                Object item = ((Spinner) sp).getSelectedItem();
                if (item != null) return item.toString();
                View sv = ((Spinner) sp).getSelectedView();
                if (sv instanceof TextView && ((TextView) sv).getText() != null) {
                    return ((TextView) sv).getText().toString();
                }
            }
            if (sp instanceof TextView && ((TextView) sp).getText() != null) {
                return ((TextView) sp).getText().toString();
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static View.OnClickListener getExistingClickListener(View v) {
        try {
            Field liField = View.class.getDeclaredField("mListenerInfo");
            liField.setAccessible(true);
            Object li = liField.get(v);
            if (li == null) return null;
            Field clickField = li.getClass().getDeclaredField("mOnClickListener");
            clickField.setAccessible(true);
            return (View.OnClickListener) clickField.get(li);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Activity resolveActivity(Context ctx) {
        if (ctx instanceof Activity) return (Activity) ctx;
        while (ctx instanceof android.content.ContextWrapper) {
            ctx = ((android.content.ContextWrapper) ctx).getBaseContext();
            if (ctx instanceof Activity) return (Activity) ctx;
        }
        return sCurrentActivity.get();
    }

    private static int resId(Context ctx, String name) {
        return ctx.getResources().getIdentifier(name, "id", ctx.getPackageName());
    }

    private void captureQueryFromIntent(Intent intent) {
        if (intent == null) return;
        String q = intent.getStringExtra("query");
        if (q == null) q = intent.getStringExtra("search_query");
        if (q != null && !q.trim().isEmpty()) sLastCapturedQuery = q.trim();
        else if (intent.getData() != null) {
            String sq = intent.getData().getQueryParameter("search_query");
            if (sq != null && !sq.trim().isEmpty()) sLastCapturedQuery = sq.trim();
        }
    }

    // ---- Mini UI helpers ----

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

    private static EditText addMiniInput(Context ctx, LinearLayout parent, String label, String hint) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(Color.parseColor("#B0B0B0"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setPadding(dp(ctx, 2), dp(ctx, 5), 0, dp(ctx, 2));
        parent.addView(tv);
        EditText et = makeInlineBox(ctx, hint);
        parent.addView(et);
        return et;
    }

    private static EditText makeInlineBox(Context ctx, String hint) {
        EditText et = new EditText(ctx);
        et.setHint(hint);
        et.setHintTextColor(Color.parseColor("#6E6E6E"));
        et.setTextColor(Color.WHITE);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        et.setSingleLine(true);
        et.setBackground(roundRect(ctx, "#2A2A2A", 7, "#3E3E3E", 0.8f));
        et.setPadding(dp(ctx, 9), dp(ctx, 6), dp(ctx, 9), dp(ctx, 6));
        return et;
    }

    private static TextView makeSmallChip(Context ctx, String text, String bgHex, String fgHex) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        styleSmallChip(ctx, tv, bgHex, fgHex);
        return tv;
    }

    private static void styleSmallChip(Context ctx, TextView tv, String bgHex, String fgHex) {
        tv.setTextColor(Color.parseColor(fgHex));
        tv.setBackground(roundRect(ctx, bgHex, 14, "#444444", 0.6f));
        tv.setPadding(dp(ctx, 10), dp(ctx, 5), dp(ctx, 10), dp(ctx, 5));
    }

    private static View space(Context ctx, int dpW) {
        View v = new View(ctx);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(ctx, dpW), dp(ctx, dpW)));
        return v;
    }

    private static GradientDrawable roundRect(Context ctx, String fillHex, float rDp, String strokeHex, float strokeDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.parseColor(fillHex));
        g.setCornerRadius(dp(ctx, rDp));
        if (strokeDp > 0 && strokeHex != null) g.setStroke(Math.max(1, dp(ctx, strokeDp)), Color.parseColor(strokeHex));
        return g;
    }

    private static int dp(Context ctx, float dp) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, ctx.getResources().getDisplayMetrics());
    }
}
