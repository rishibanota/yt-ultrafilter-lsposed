package io.ultrafilter.yt;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Persistent storage for presets, blocked channels, watched IDs, history, and settings. */
public class Store {
    public static final String PREFS = "yt_ultrafilter_prefs";
    private static final String KEY_CUSTOM_PRESETS = "custom_presets";
    private static final String KEY_BLOCKED_CHANNELS = "blocked_channels";
    private static final String KEY_WATCHED_IDS = "watched_ids";
    private static final String KEY_HISTORY = "search_history";
    private static final String KEY_LAST_FILTER = "last_filter_json";
    private static final String KEY_HOOK_PILL = "hook_pill_enabled";
    private static final String KEY_HOOK_DSL = "hook_intercept_dsl";
    private static final String KEY_HOOK_ALL = "hook_intercept_all";

    private final SharedPreferences sp;

    public Store(Context ctx) {
        this.sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public List<FilterSpec> getCustomPresets() {
        return FilterSpec.presetsFromJson(sp.getString(KEY_CUSTOM_PRESETS, "[]"));
    }

    public void saveCustomPreset(FilterSpec spec) {
        List<FilterSpec> list = getCustomPresets();
        list.removeIf(p -> p.presetName.equalsIgnoreCase(spec.presetName));
        list.add(0, spec.copy());
        sp.edit().putString(KEY_CUSTOM_PRESETS, FilterSpec.presetsToJson(list)).apply();
    }

    public void deleteCustomPreset(String name) {
        List<FilterSpec> list = getCustomPresets();
        list.removeIf(p -> p.presetName.equalsIgnoreCase(name));
        sp.edit().putString(KEY_CUSTOM_PRESETS, FilterSpec.presetsToJson(list)).apply();
    }

    public Set<String> getBlockedChannels() {
        return new LinkedHashSet<>(sp.getStringSet(KEY_BLOCKED_CHANNELS, new LinkedHashSet<>()));
    }

    public void blockChannel(String nameOrId) {
        if (nameOrId == null || nameOrId.trim().isEmpty()) return;
        Set<String> s = getBlockedChannels();
        s.add(nameOrId.trim().toLowerCase());
        sp.edit().putStringSet(KEY_BLOCKED_CHANNELS, s).apply();
    }

    public void clearBlockedChannels() {
        sp.edit().remove(KEY_BLOCKED_CHANNELS).apply();
    }

    public Set<String> getWatchedIds() {
        return new LinkedHashSet<>(sp.getStringSet(KEY_WATCHED_IDS, new LinkedHashSet<>()));
    }

    public void markWatched(String id) {
        if (id == null || id.trim().isEmpty()) return;
        Set<String> s = getWatchedIds();
        s.add(id.trim());
        // Keep last 500
        if (s.size() > 500) {
            List<String> l = new ArrayList<>(s);
            s = new LinkedHashSet<>(l.subList(l.size() - 500, l.size()));
        }
        sp.edit().putStringSet(KEY_WATCHED_IDS, s).apply();
    }

    public void clearWatched() {
        sp.edit().remove(KEY_WATCHED_IDS).apply();
    }

    public List<String> getHistory() {
        List<String> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(sp.getString(KEY_HISTORY, "[]"));
            for (int i = 0; i < arr.length(); i++) out.add(arr.optString(i));
        } catch (Exception ignored) {}
        return out;
    }

    public void addHistory(String dsl) {
        if (dsl == null || dsl.trim().isEmpty()) return;
        String clean = dsl.trim();
        List<String> h = getHistory();
        h.removeIf(x -> x.equalsIgnoreCase(clean));
        h.add(0, clean);
        if (h.size() > 30) h = h.subList(0, 30);
        JSONArray arr = new JSONArray();
        for (String x : h) arr.put(x);
        sp.edit().putString(KEY_HISTORY, arr.toString()).apply();
    }

    public void saveLastFilter(FilterSpec f) {
        sp.edit().putString(KEY_LAST_FILTER, f.toJson().toString()).apply();
    }

    public FilterSpec loadLastFilter() {
        try {
            String raw = sp.getString(KEY_LAST_FILTER, null);
            if (raw != null) return FilterSpec.fromJson(new org.json.JSONObject(raw));
        } catch (Exception ignored) {}
        return new FilterSpec();
    }

    public boolean isPillEnabled() { return sp.getBoolean(KEY_HOOK_PILL, false); }
    public boolean isInterceptDsl() { return sp.getBoolean(KEY_HOOK_DSL, true); }
    public boolean isInterceptAll() { return sp.getBoolean(KEY_HOOK_ALL, false); }

    public void setHookPrefs(boolean pill, boolean dsl, boolean all) {
        sp.edit()
                .putBoolean(KEY_HOOK_PILL, pill)
                .putBoolean(KEY_HOOK_DSL, dsl)
                .putBoolean(KEY_HOOK_ALL, all)
                .apply();
    }
}
