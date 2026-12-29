# YT UltraFilter

A tiny (~85 KB), **headless Xposed / LSPosed module** that upgrades the **original Search filters popup** inside **YouTube**, **ReVanced YouTube**, and **ReVanced Extended** with **28 ultra-advanced Google-style search filters** — zero launcher icon, zero separate app switching, zero floating clutter by default.

> **Pure in-process integration:** Everything runs directly inside YouTube's own process. You cannot open YT UltraFilter as a standalone app — just enable it in LSPosed and use **⋮ → Search filters** inside YouTube.

---

## Supported Apps
Pre-scoped automatically in LSPosed / Xposed:
- **YouTube** (`com.google.android.youtube`)
- **ReVanced YouTube** (`app.revanced.android.youtube`)
- **ReVanced Extended / RVX** (`app.rvx.android.youtube`)

**Requirements:**
- Android 8.0+ (`minSdk 26`, tested on Android 10–14)
- Rooted device with **LSPosed** (classic Xposed API 82; works on LSPosed v1.8.6+) or compatible Xposed framework

---

## Installation (2 Minutes)
1. Download the latest signed APK from [**Releases**](../../releases/latest) (`YT-UltraFilter-v2.5.0.apk`).
2. Install the APK normally (you will **not** see a home-screen icon — that's intentional).
3. Open **LSPosed Manager** → **Modules** → **YT UltraFilter** → toggle **ON**.
4. Select your target app(s): **YouTube**, **ReVanced YouTube**, and/or **ReVanced Extended** (all three are pre-listed in scope).
5. Force-stop and reopen YouTube.

---

## How to Use

### Method 1 — Inside YouTube's Original Search Filters Popup
1. Search anything in YouTube.
2. Tap **⋮ (More options) → Search filters**.
3. Scroll right below **Purchased** to see the embedded **`Ω Ultra Filters`** section:
   - One-tap **Lenses**: *Videos Only*, *Shorts Only*, *Deep Tutorials*, *Breaking `<6h`*, *Hidden Gems*, *Outlier Viral 3×*, *Has GitHub Link*, *4K CC*
   - Inline quick inputs: *Must be in Title*, *Must be in FULL Description*, *`#Hashtags`*, *Exclude `-word`*, *After / Before exact Date+Time pickers*, *Min/Max Duration*, *Min/Max Views*
   - Tap **`All 28 Filters (Tags, Captions, Outlier, Regex)…`** for the full 6-tab filter builder
4. Tap **Apply**:
   - **Leave all Ultra fields empty** → YouTube's normal native `Apply` runs untouched.
   - **Fill any Ultra field or Lens** → merges your query (`#search_query`) + any native dropdown/chip selections (`Type`, `Duration`, `Upload date`, `Prioritize`, `4K`, `HD`, `HDR`, `CC`, `Creative Commons`, `360°`, `VR180`, `3D`, `Location`) and shows a native-styled **full-width 16:9 results feed** right inside YouTube.
5. Tap any video to play straight inside YouTube, or press **← / Back** to return to normal search.

### Method 2 — Google-Style DSL Right Inside YouTube's Search Bar
Type any Ultra operator directly in YouTube's search bar and hit Enter:

```text
linux "docker compose" -shorts type:video dur:10m-45m desc:github sort:views
ai news last:24h type:video vel:>200/h sort:vel
rust title:async caption:"memory leak" dur:>15m pages:5
indie game devlog views:5k-100k subs:<50k outlier:>3 sort:outlier
python after:2026-01-01T00:00 before:2026-12-31T23:59 #tutorial -link:amzn.to caps:<45
```

---

## All 28 Ultra Filters

### Keywords, Phrases, Hashtags & Hidden Metadata
| Filter | DSL Syntax | Notes |
|---|---|---|
| Compulsory words (ALL) | `all:word` | Every word must appear (no semantic drift) |
| Exact phrase(s) | `"exact phrase"` | Hard-verified locally |
| Any word (OR) | `any:word` | At least one must match |
| Exclude words | `-word` / `exclude:word` | Checked across title, desc, channel, tags & hashtags |
| Field scope | UI dropdown | All fields, Title only, Description only, Channel only |
| Whole-word / Case-sensitive | UI toggle | Precision matching |
| Java Regex | `regex:\b202[5-6]\b` | Full regex matching |
| Must be in Title | `title:benchmark` | Title-only constraint |
| Full Description (Deep Scan) | `desc:github` | Scans untruncated `shortDescription` via InnerTube player API |
| Hashtags | `#rust` / `-#shorts` | Required, any, or excluded hashtags |
| Hidden SEO Tags | `tag:tutorial` / `-tag:prank` | Searches hidden `videoDetails.keywords` |
| External Links | `link:github.com` / `-link:amzn.to` | Require repos/docs or drop affiliate spam |
| Chapter Search | `chapter:benchmark` | Matches chapter titles + adds **timestamp jump** in `⋮` menu |
| Spoken Transcript / Captions | `caption:"memory leak"` | Scans caption tracks + jumps straight to spoken timestamp |

### Custom Date, Time & Interval
- **Exact Date + Clock Time:** `after:2026-01-01T09:00` / `before:2026-12-31T23:59` (DatePicker + TimePicker in UI; uses exact ISO-8601 `publishDate` in Deep Scan)
- **Quick Relative Interval:** `last:6h`, `past:7d`, `within:30d`, `last:2w`, `last:3mo`, `last:1y` (supports human units directly in the UI *and* one-tap `1h`–`1y` pills inside YouTube's popup!)
- **Minimum Age:** `minage:3d` (skip brand-new uploads)
- **Time-of-Day Publish Window:** `tod:09:00-18:00` (supports overnight like `22:00-06:00`)
- **Day-of-Week:** `days:weekday` / `days:weekend`

### Format, Duration, Quality & Category
- **Strict Content Mode (`type:`):** `video` (hard-blocks Shorts shelves, `/shorts/`, vertical `≤180s`, `#shorts`), `short`, `live`, `upcoming`, `nolive`, `playlist`, `channel`
- **Exact Duration Range (`dur:`):** `dur:90s-8m`, `dur:>45m`, `dur:<60s`
- **Real InnerTube `sp` Protobuf flags:** `4k:1`, `hd:1`, `hdr:1`, `subs_cc:1`, `cc:1` (Creative Commons), `360:1`, `vr:1`, `3d:1`, `loc:1`
- **Category Filter (`cat:`):** e.g. `cat:"Science & Technology"`

### Audience, Channel, Velocity & Anti-Noise Shield
- **Views Range:** `views:1k-50k`, `views:>1m`
- **Viral Velocity:** `vel:>200/h` (views per hour)
- **Channel Subscribers:** `subs:<50k` (requires Subs scan)
- **Outlier Score:** `outlier:>3.0` (views ÷ subscribers — finds breakout hits from small channels!)
- **Channel Allowlist / Blocklist:** `channel:@handle` / `-channel:spam` + one-tap permanent **Block Channel** from any card
- **Region & Language Override:** `gl:US` / `gl:IN`, `hl:en` / `hl:hi`, plus **Title Script filter** (`script:latin|devanagari|cjk|cyrillic|arabic|no_cjk`)
- **Anti-Clickbait Shield:** `caps:<45`, `emoji:<2`, `clickbait:0`, `watched:0`, `members:0`, Mix auto-playlist hiding

### Extra Power Tools
- 10 built-in **Lenses** + Save custom Lenses + **Import/Export JSON recipes**
- Multi-criterion re-sort across all scanned pages (`sort:newest|oldest|views|least|shortest|longest|vel|outlier|score`)
- **True infinite scroll** via YouTube InnerTube continuation tokens (automatically loads more batches as you scroll, with smooth ViewHolder recycling and circular channel avatars)
- **Multi-wave deep discovery:** Chains `visitorData` sessions across `Primary`, `Upload Date`, `View Count`, `All Shelves`, broader date buckets, and the `ANDROID` InnerTube client (plus optional opt-in YouTube Web cookies) so hard niche queries keep loading hundreds of unique videos.
- **Zero-loss state persistence:** Tapping a video preserves your exact filters, loaded infinite-scroll list, and pixel scroll position — a temporary **`↩ Results (N)`** chip (and **`Resume Last Results`** button inside `Search filters`) restores everything instantly with zero re-fetching, and marks opened videos as `Viewed`.
- Auto-fills extra pages when strict filters return few initial matches, with **in-memory Deep Scan caching** (instant re-filter!)
- One-tap **Copy `yt-dlp` command**, **Share URLs**, **Copy DSL**, **View Hidden SEO Tags**, **Jump to Chapter**, and optional toggle to show/hide a floating `Ω` pill (off by default).

---

## Building From Source
Pure Java + Android SDK (no Gradle, no AndroidX, no bloated dependencies):

```bash
# Prerequisites: JDK 17+, Android SDK platform 34, build-tools 35.0.0, de.robv.android.xposed:api:82 jar
chmod +x build.sh
ANDROID_SDK=/path/to/sdk XPOSED_JAR=/path/to/api-82.jar ./build.sh
```

The signed APK is written to `build/YT-UltraFilter.apk`. To sign with your own keystore:

```bash
ANDROID_SDK=/path/to/sdk XPOSED_JAR=/path/to/api-82.jar \
KEYSTORE_PATH=/path/to/release.jks KEYSTORE_ALIAS=your_alias \
KEYSTORE_PASS=your_pass KEY_PASS=your_key_pass ./build.sh
```

---

## Honest Limitations & Privacy
- **No tracking, no backend, no API keys:** Queries go directly from your device to YouTube's public InnerTube endpoints (`youtubei/v1/search`, `/player`, `/browse`).
- **YouTube's search cap still applies:** Client-side filtering can only filter/re-sort candidates returned across paginated results (up to 10 pages).
- **Deep Scan / Captions / Subs rate limits:** Full descriptions, exact ISO `publishDate`, hidden SEO tags, and chapters work anonymously via `/player`. Heavy `caption:` or `subs:` scans depend on YouTube allowing anonymous requests from your IP and skip gracefully if rate-limited.
- **No secrets included:** Release builds are signed locally; no signing keys or credentials are stored in this repository.

## License
[MIT](LICENSE)
