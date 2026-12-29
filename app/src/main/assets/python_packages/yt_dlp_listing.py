"""Metadata listing, channel/subscription feed lookup, search, and URL probing for yt_dlp_wrapper."""
import json
import os
import re
import time
import yt_dlp
from yt_dlp.networking.impersonate import ImpersonateTarget
from comfort_events import event
from yt_dlp_patches import _impersonate_available, _ensure_preprocessed_player_cache
from yt_dlp_extras import _LastError, _Logger, _apply_extra_args


# Listed as subtitles by some sites but are chat replays, not captions.
_NOT_SUBTITLES = {"live_chat", "rechat"}


def _video_language(info):
    """The video's own language: what the site says, else its original audio track's (YouTube
    marks it among dubs, and tags a lone track from its speech recognition), else the code of
    YouTube's "-orig" automatic caption (that speech-recognition track)."""
    if info.get("language"):
        return info["language"]
    audio = [f for f in info.get("formats") or [] if f.get("language") and f.get("acodec") not in (None, "none")]
    original = next((f["language"] for f in audio if (f.get("language_preference") or 0) >= 10), None)
    if original or len({f["language"] for f in audio}) == 1:
        return original or audio[0]["language"]
    return next((k[:-len("-orig")] for k in info.get("automatic_captions") or {} if k.endswith("-orig")), None)


def _subtitle_choices(info):
    """What the preview sheet offers: every uploaded track, then the original-language automatic
    caption when nothing uploaded covers that language, plus the video's language and whether the
    site translates captions (YouTube: automatic tracks beyond the original's)."""
    uploaded = [k for k in info.get("subtitles") or {} if k not in _NOT_SUBTITLES]
    automatic = info.get("automatic_captions") or {}
    tracks = [{"code": k, "auto": False} for k in uploaded]
    orig = next((k[:-len("-orig")] for k in automatic if k.endswith("-orig")), None)
    if orig and not any(k.lower() == orig.lower() or k.lower().startswith(orig.lower() + "-") for k in uploaded):
        tracks.append({"code": orig, "auto": True})
    result = {}
    if tracks:
        result["subtitles"] = tracks
    language = _video_language(info)
    if language:
        result["language"] = language
    # The original track comes twice ("en" and "en-orig"); anything else is a translation.
    if orig and any(k != orig and not k.endswith("-orig") for k in automatic):
        result["subtitle_translations"] = True
    return result


def search(query, count=20, proxy_url=None, page=1, cookies_path=None):
    """YouTube search for the app's search screen: one JSON object, {"results": [...]}, each a
    video's link, title, channel, length and thumbnail. A flat listing — the search page only, no
    per-video extraction — so it takes a second or two. `page` (1-based) asks for the next
    `count` results after the earlier pages'."""
    count = max(1, min(int(count or 20), 50))
    page = max(1, int(page or 1))
    opts = {
        "quiet": True,
        "no_warnings": True,
        "extract_flat": "in_playlist",
        "skip_download": True,
        "playliststart": (page - 1) * count + 1,
        "playlistend": page * count,
    }
    if proxy_url:
        opts["proxy"] = proxy_url
    if cookies_path:
        opts["cookiefile"] = cookies_path
    try:
        with yt_dlp.YoutubeDL(opts) as ydl:
            info = ydl.extract_info(f"ytsearch{page * count}:{query}", download=False)
    except Exception as e:  # noqa: BLE001 - reported to the app as the screen's error
        return json.dumps({"error": str(e)})
    results = []
    for entry in (info or {}).get("entries") or []:
        video_id = entry.get("id")
        if not video_id:
            continue
        # Channels and playlists can come up in a search too; only videos open as a download.
        if entry.get("ie_key") not in (None, "Youtube"):
            continue
        thumbnails = entry.get("thumbnails") or []
        thumbnail = thumbnails[-1].get("url") if thumbnails else None
        results.append({
            "id": video_id,
            "url": entry.get("url") or f"https://www.youtube.com/watch?v={video_id}",
            "title": entry.get("title") or "",
            "channel": entry.get("channel") or entry.get("uploader") or "",
            "duration": entry.get("duration"),
            "views": entry.get("view_count"),
            "thumbnail": thumbnail or f"https://i.ytimg.com/vi/{video_id}/hqdefault.jpg",
            "live": entry.get("live_status") == "is_live",
        })
    return json.dumps({"results": results})


# A YouTube channel's own address with no tab picked (or its "home"/"featured" tab): yt-dlp lists
# that as the channel's tabs — Videos, Shorts, Live, each fully listed — not as its uploads.
_YT_CHANNEL_HOME_RE = re.compile(
    r"^(https?://(?:www\.|m\.)?youtube\.com/(?:@[^/?#]+|channel/UC[\w-]+|c/[^/?#]+|user/[^/?#]+))"
    r"(?:/(?:featured|home))?/?(?:[?#].*)?$", re.I)


def _channel_videos_url(url):
    """A bare YouTube channel address pointed at its Videos tab; anything else as it is. Left
    alone, yt-dlp lists the channel's tabs (Videos, Shorts, Live) rather than its videos, so the
    download sheet showed two rows called "Videos" and "Shorts" and downloaded those whole. The
    preview listing and the download both go through this, as the items picked in the one are
    matched to the other by their place in the list."""
    home = _YT_CHANNEL_HOME_RE.match((url or "").strip())
    return home.group(1) + "/videos" if home else _giphy_file_url(url)


# A GIF or sticker on Giphy, as its page ("giphy.com/gifs/cat-funny-<id>", "…/gifs/<id>") or a
# file of it ("media.giphy.com/media/<id>/giphy.gif", "i.giphy.com/<id>.webp"). Giphy's clips
# (videos with sound) aren't these.
_GIPHY_RE = re.compile(
    r"^https?://(?:(?:www\.)?giphy\.com/(?:gifs|stickers)/(?:[^/?#]*-)?"
    r"|media\d*\.giphy\.com/media/(?:v1\.[^/]+/)?|i\.giphy\.com/(?:media/)?)"
    r"([A-Za-z0-9]{8,})(?:[/?#.]|$)",
    re.IGNORECASE,
)


def _giphy_file_url(url):
    """A Giphy GIF's own MP4 for its page: yt-dlp has no Giphy extractor, and its generic one
    took a link in the page back to the page itself, saving the web page as an .mp4 that wouldn't
    play (found testing new sites). The MP4 is the GIF Giphy shows; anything else as it is."""
    found = _GIPHY_RE.match((url or "").strip())
    return f"https://i.giphy.com/{found.group(1)}.mp4" if found else url


def _short_error(e):
    # yt-dlp's DownloadError reads "ERROR: [youtube:tab] @x: This channel does not exist." plus,
    # sometimes, a line of advice; the app shows this to a person, so just the sentence itself.
    msg = (str(e) or e.__class__.__name__).strip().splitlines()[0]
    msg = re.sub(r"^ERROR:\s*", "", msg)
    msg = re.sub(r"^\[[^\]]+\]\s*(?:[^\s:]+:\s+)?", "", msg)
    return msg or "Couldn't read this link"


def latest_entries(url, limit=30, proxy_url=None, cookies_path=None):
    """What a channel or playlist has put up lately, for Subscriptions to compare against what it
    saw at its last check. One JSON object: the source's name, uploader, picture and address, and
    its first `limit` entries (id, watch link, title, date, length, thumbnail) in the order the page
    itself lists them — newest first, for a channel's Videos tab. {"error": "..."} on failure.

    It runs often and in the background, so it must be cheap: a flat listing that stops after
    `limit` entries (yt-dlp fetches no further pages of the list, and no video page at all), the
    same as search(). A bare YouTube channel address is pointed at its Videos tab first — left
    alone, yt-dlp lists every tab of the channel in full, which took 17 s for one channel against 3
    for its Videos tab, and mixes Shorts and streams in with the uploads.

    Dates: a flat YouTube listing has no upload date, only "3 days ago"; the approximate_date
    extractor arg turns that into a timestamp, so upload_date here is that day, not exact — fine
    for "new since last time", which goes by id anyway."""
    # Up to 1000: a playlist is listed whole (Subscriptions can't rely on its first entries being
    # its newest), and a flat listing pages through YouTube's 100-a-page list quickly.
    try:
        limit = max(1, min(int(limit or 30), 1000))
    except ValueError:
        limit = 30
    url = _channel_videos_url(url)
    opts = {
        "quiet": True,
        "no_warnings": True,
        "no_color": True,
        # PythonRuntime merges stderr into the same stream the JSON line is read from, so even
        # yt-dlp's own "ERROR: ..." line (which it prints before raising) stays out of it — the
        # message reaches the app in the JSON instead.
        "logger": _Logger(None),
        "extract_flat": "in_playlist",
        "skip_download": True,
        "playlistend": limit,
        "extractor_args": {"youtubetab": {"approximate_date": [""]}},
    }
    if proxy_url:
        opts["proxy"] = proxy_url
    if cookies_path:
        opts["cookiefile"] = cookies_path
    try:
        with yt_dlp.YoutubeDL(opts) as ydl:
            info = ydl.extract_info(url, download=False)
    except Exception as e:  # noqa: BLE001 - reported to the app as the subscription's error
        return json.dumps({"error": _short_error(e)})
    if not info:
        return json.dumps({"error": "Nothing could be read from this link"})
    entries = info.get("entries")
    if entries is None:
        return json.dumps({"error": "This link is a single item, not a channel or playlist"})
    entries = list(entries)
    # A channel address the rewrite above didn't recognise can still come back as its tabs
    # (each one a nested, already-listed playlist): take the Videos tab's own entries.
    tabs = [t for t in entries if t and t.get("_type") == "playlist" and t.get("entries") is not None]
    if tabs and len(tabs) == len(entries):
        videos = next((t for t in tabs if (t.get("webpage_url") or "").rstrip("/").endswith("/videos")), tabs[0])
        entries = list(videos.get("entries") or [])

    channel_id = info.get("channel_id")
    is_channel = bool(channel_id) and info.get("id") == channel_id
    # A channel tab is titled "<Channel> - Videos"; the app wants the channel's own name.
    title = (info.get("channel") or info.get("uploader")) if is_channel else None
    title = title or info.get("title") or info.get("id") or url
    thumbs = [t for t in (info.get("thumbnails") or []) if t.get("url")]
    # A channel's thumbnails are its banners and its avatar; the avatar is the one to show.
    avatar = next((t for t in thumbs if t.get("id") == "avatar_uncropped"), None)
    thumbnail = (avatar or (thumbs[-1] if thumbs else {})).get("url") or info.get("thumbnail")

    out = []
    for entry in entries:
        if not entry or len(out) >= limit:
            continue
        ie_key = entry.get("ie_key")
        video_id = entry.get("id")
        if ie_key == "Youtube" and video_id:
            entry_url = f"https://www.youtube.com/watch?v={video_id}"
        elif ie_key and ie_key.startswith("Youtube"):
            continue  # a playlist or channel listed inside a YouTube tab, not an upload
        else:
            entry_url = entry.get("webpage_url") or entry.get("url")
        if not entry_url:
            continue
        upload_date = entry.get("upload_date")
        if not upload_date and entry.get("timestamp"):
            upload_date = time.strftime("%Y%m%d", time.gmtime(entry["timestamp"]))
        entry_thumbs = [t for t in (entry.get("thumbnails") or []) if t.get("url")]
        out.append({
            "id": str(video_id or entry_url),
            "url": entry_url,
            "title": entry.get("title"),
            "upload_date": upload_date,
            "duration": entry.get("duration"),
            "thumbnail": entry.get("thumbnail") or (entry_thumbs[-1]["url"] if entry_thumbs else None),
        })
    return json.dumps({
        "title": title,
        "uploader": info.get("uploader") or info.get("channel"),
        "thumbnail": thumbnail,
        "webpage_url": info.get("webpage_url") or url,
        "entries": out,
    })


def probe(url):
    # "1" if yt-dlp has a real (non-generic) extractor for url, "0" if not, "?" when the check
    # itself failed (EngineProbe reads that as unknown). GenericIE.suitable() always returns True (it's yt-dlp's own catch-all fallback
    # used only when nothing else matches) so it's explicitly excluded here — including it
    # would make every URL "match" and defeat the whole point of this probe. suitable()
    # wraps _match_valid_url(), pure regex, no network I/O.
    try:
        import yt_dlp.extractor
        for ie in yt_dlp.extractor.gen_extractor_classes():
            if ie.__name__ == "GenericIE":
                continue
            try:
                if ie.suitable(url):
                    return "1"
            except Exception:
                continue
        return "0"
    except Exception:
        return "?"


# Settings' / the preview sheet's quality chips (GalleryDlPreferences.VideoQuality names) and the
# resolution cap download() sorts by for each; "audio" is the audio-only selector.
_QUALITY_CAPS = (("BEST", None), ("P2160", 2160), ("P1440", 1440), ("P1080", 1080), ("P720", 720), ("P480", 480),
                 ("AUDIO_ONLY", "audio"))


def _audio_languages(info):
    """A video's audio tracks by language (its original and each dub), for the preview sheet's
    audio language picker: [{"code": "en-US", "original": true}, {"code": "es", ...}], original
    first. Empty when there's only one, which is most videos."""
    found = {}
    for f in info.get("formats") or []:
        language = f.get("language")
        if not language or f.get("acodec") in (None, "none"):
            continue
        original = (f.get("language_preference") or 0) >= 10 or "original" in (f.get("format_note") or "")
        found[language] = found.get(language, False) or original
    if len(found) < 2:
        return []
    return [{"code": c, "original": o} for c, o in sorted(found.items(), key=lambda kv: (not kv[1], kv[0]))]


_SIZE_INFO_KEYS = (
    "id", "title", "ext", "duration", "is_live", "live_status", "protocol",
    "uploader", "extractor", "extractor_key", "webpage_url", "original_url",
    "filesize", "filesize_approx", "tbr", "vbr", "abr", "width", "height",
    "fps", "vcodec", "acodec", "dynamic_range", "language", "language_preference",
)


def _sizes_by_quality(info, sanitized=None):
    """What each quality chip would actually download, in bytes, keyed "P720|mkv" etc. — so the
    preview sheet can show the size of the chip that's selected instead of always the best format's
    (reported live: 720 selected, 718 MB shown — the 4K size). Runs download()'s own format choice
    (same selector, same res:<cap> sort, same MP4 codec bias) against the extraction already in
    hand; yt-dlp only sorts and picks here, it doesn't fetch anything. A choice whose size any part
    doesn't report is left out rather than shown too small."""
    if not info or not info.get("formats") or info.get("entries") is not None:
        return None
    base_src = sanitized if isinstance(sanitized, dict) else yt_dlp.YoutubeDL.sanitize_info(info)
    raw_formats = base_src.get("formats") or []
    if not raw_formats:
        return None
    # Strip heavy non-format metadata (automatic_captions, thumbnails, heatmap, chapters, etc.)
    # and requested_formats/requested_downloads so each format-selection pass only sees the
    # lightweight format list instead of serializing and JSON-parsing hundreds of KB 13 times.
    thin_base = {k: base_src[k] for k in _SIZE_INFO_KEYS if k in base_src}
    thin_formats = [dict(f) for f in raw_formats if isinstance(f, dict)]
    sizes = {}
    for ext in ("mkv", "mp4"):
        for name, cap in _QUALITY_CAPS:
            if cap == "audio":
                if ext == "mp4":
                    continue
                fmt, sort = "bestaudio[ext=m4a]/bestaudio/best", []
            else:
                fmt = "bestvideo*+bestaudio/best"
                sort = ([f"res:{cap}"] if cap else []) + (["ext:mp4:m4a", "proto", "vcodec:h264", "acodec:aac"] if ext == "mp4" else ["proto"])
            probe = dict(thin_base)
            probe["formats"] = [dict(f) for f in thin_formats]
            try:
                with yt_dlp.YoutubeDL({"quiet": True, "no_warnings": True, "simulate": True, "skip_download": True,
                                       "format": fmt, "format_sort": sort}) as y:
                    picked = y.process_ie_result(probe, download=False)
            except Exception:
                continue
            parts = (picked or {}).get("requested_formats") or [picked or {}]
            part_sizes = [f.get("filesize") or f.get("filesize_approx") for f in parts]
            if part_sizes and all(part_sizes):
                sizes[f"{name}|{ext}"] = int(sum(part_sizes))
    for name, _ in _QUALITY_CAPS:
        if name == "AUDIO_ONLY" and f"{name}|mkv" in sizes:
            sizes[f"{name}|mp4"] = sizes[f"{name}|mkv"]
    return sizes or None


def list_info(url, cookies_path=None, extra_args=None, js_runtime_path=None, impersonate=False, info_cache_path=None,
              limit=None):
    """Extracts metadata only (no download) via yt-dlp's own extractor — used for the share-sheet
    item picker's preview, specifically to get a *real*, directly fetchable thumbnail image URL
    for video items. gallery-dl's own listing gives every video item an internal "ytdl:"-prefixed
    pseudo-URL for its delegated yt-dlp download path (see gallery_dl_wrapper.py's CallbackWriter
    comment) rather than a plain image — Coil can't render a preview frame from that, so it shows
    up blank. yt-dlp's extractor, run here in metadata-only mode, already resolves each item's real
    poster-frame URL as part of normal extraction (see download()'s own `[thumbnail]` callback
    line above), regardless of whether anything actually downloads.

    Returns JSON on stdout: a single video is {"title":..., "thumbnail":...}; a multi-item source
    (a carousel/playlist url given to yt-dlp directly) is {"entries": [{"title", "thumbnail"}, ...]}
    in the same top-to-bottom order gallery-dl's own listing enumerates the same post in — the
    Kotlin side correlates the two listings by that shared ordering, not by id (the two engines
    don't share an item-numbering scheme). {"error": "..."} on failure — callers fall back to
    treating this the same as "nothing usable came back" rather than crashing the whole listing
    over a preview-only enrichment step.

    [limit] lists only a playlist's first that-many entries (a channel's newest), with "has_more"
    true when it stopped there — the preview sheet loads the rest on request. A channel lists
    hundreds of videos and took ~45 s whole on the phone, to then have one checked."""
    url = _channel_videos_url(url)
    try:
        limit = int(limit) if limit else None
    except ValueError:
        limit = None
    errors = _LastError()
    ydl_opts = {
        "quiet": True,
        # "quiet" alone only suppresses yt-dlp's normal progress/info output — WARNING/ERROR lines
        # (e.g. a missing JS-challenge-solver component) still print straight to stdout by default.
        # This module has no logger wired in here (unlike download()'s own _Logger, which routes
        # through the per-line callback instead), so those warnings were landing directly in the
        # same stdout stream this function's single JSON line is printed to — corrupting it into
        # "WARNING: ...\n{...real json...}", which then fails to parse as JSON on the Kotlin side.
        # Reproduced live: every YouTube/Instagram listing failed this way until this was added.
        "no_warnings": True,
        "no_color": True,
        "skip_download": True,
        "logger": errors,
        # Same reasoning as download()'s own use of this: one bad item (a carousel's non-video
        # photo entries, which yt-dlp can't extract at all) shouldn't abort metadata extraction
        # for the whole post — those entries just come back as None in "entries" below instead.
        "ignoreerrors": "only_download",
        # Only flattens a *playlist's own child entries* (a directly-requested single video is
        # unaffected either way) — without this, listing a long playlist fully resolves every
        # single entry (a separate webpage/watch-page request per video) before returning
        # anything, which is what made a long YouTube Music playlist's preview sheet take a very
        # long time to appear with no feedback in the meantime, reported live as looking like the
        # request had failed. Most playlist extractors (YouTube/YouTube Music included) already
        # carry title/uploader/duration on the playlist page itself, so flat entries still have
        # those for _pick() below — only per-entry thumbnail/requested_formats reliably disappear,
        # which the multi-track checklist UI never rendered anyway (see GalleryDlListing's
        # TrackPreview — no per-track thumbnail field at all).
        "extract_flat": "in_playlist",
        # Deliberately NOT setting "noplaylist" at all (not even False) — reproduced live that an
        # *explicit* noplaylist=False on a single Instagram Reel URL sends its extractor down a
        # different internal path that comes back "Failed to parse JSON (... Expecting value in
        # '': line 1 column 1 ...)" every time, while leaving it unset (yt-dlp's own default,
        # matching what download() above already does successfully for the exact same URLs)
        # extracts the same Reel cleanly. Playlists/multi-item sources still expand into "entries"
        # normally either way — this only affects *which* code path a single item takes.
    }
    if cookies_path:
        ydl_opts["cookiefile"] = cookies_path
    if js_runtime_path:
        # Same reasoning as download()'s own use of this: sites like Instagram/YouTube now
        # require solving a JavaScript challenge to extract *any* real metadata, not just format
        # URLs — without this, extract_info() below fails outright for them instead of just
        # returning fewer fields.
        ydl_opts["js_runtimes"] = {"quickjs": {"path": js_runtime_path}}
    if impersonate and _impersonate_available():
        # Same "Impersonate a browser" toggle download() itself already respects (see its own,
        # identical condition) — list_info() never had any equivalent at all until this: the only
        # thing that ever impersonated a *listing* request was the removed tls-client integration's
        # own unconditional reddit.com special-case, which ignored this setting entirely and only
        # ever applied to Reddit. Reproduced live: with tls-client gone and this toggle on, a real
        # download of a Reddit share link succeeded (impersonated via curl_cffi in download() as
        # normal) while its own preview kept failing — list_info() had no wiring to curl_cffi at
        # all, on any host, regardless of the toggle. This makes the preview honor the same global
        # setting the real download already does, rather than reviving a Reddit-only special case.
        import net_resilience
        net_resilience.patch_curl_cffi()
        ydl_opts["impersonate"] = ImpersonateTarget()
    if limit and limit > 0:
        ydl_opts["playlistend"] = limit
    _apply_extra_args(ydl_opts, extra_args)

    def _pick(entry):
        if not entry:
            return None
        # uploader is for the download preview sheet's card subtitle. Several extractors only
        # populate one of these (Instagram gives "uploader", YouTube "channel", some give only
        # "uploader_id"), so fall through them rather than showing nothing when the first is absent.
        uploader = entry.get("uploader") or entry.get("channel") or entry.get("uploader_id")
        # filesize is only populated once a specific format is picked; filesize_approx is what a
        # plain extraction usually carries, so fall through to it rather than showing nothing.
        filesize = entry.get("filesize") or entry.get("filesize_approx")
        # For the Trim screen's own ExoPlayer preview (Kotlin side reads "url"/"requested_formats"/
        # "duration" — see DownloadPreviewSheet.kt's TrimVideoScreen and GalleryDlListing's
        # fetchPreviewInfo). extract_info() already resolves yt-dlp's normal default format
        # selection even with download=False (same mechanism --dump-json relies on), so these are
        # already sitting on `entry` here — just never used to reach this point before. A single
        # progressive format lands on "url" directly; an adaptive one (YouTube's usual case, no
        # single file has both video+audio) needs both halves merged client-side, hence
        # requested_formats. Trimmed to bare {"url": ...} dicts rather than forwarded whole:
        # yt-dlp's real requested_formats entries carry dozens of fields (format tables, HTTP
        # headers, ...) that both bloat this JSON line for no reason and were never meant to leave
        # the process.
        requested_formats = entry.get("requested_formats")
        # A flat-extracted playlist entry (extract_flat="in_playlist" — see list_info()'s own
        # ydl_opts above) doesn't populate the singular "thumbnail" field: that's yt-dlp's own
        # best-pick result from fully processing a video, which flat mode skips — reproduced live,
        # every row of a real 150-track playlist fell back to a blank placeholder instead of its
        # real thumbnail. What flat mode does carry per entry is "thumbnails" (plural), so fall
        # back to its own last entry (yt-dlp's own convention: highest quality sorts last) — the
        # same workaround Seal, another yt-dlp-based Android downloader, uses for its own flat
        # playlist rows.
        thumbnails = entry.get("thumbnails")
        thumbnail = entry.get("thumbnail") or (thumbnails[-1].get("url") if thumbnails else None)
        # artist/album: for the download preview sheet's own song-styled card/subtitle — same
        # fields download()'s own [artist]/[album] callback lines already read off this same
        # info-dict (see its own doc comment there), just also surfaced during listing so the
        # sheet can show them before a download ever starts.
        return {
            "title": entry.get("title"),
            "thumbnail": thumbnail,
            "uploader": uploader,
            "artist": entry.get("artist") or entry.get("creator"),
            "album": entry.get("album"),
            "filesize": filesize,
            "duration": entry.get("duration"),
            "url": entry.get("url"),
            # Whether "url" is the media itself (a chosen format), not the entry's page as a flat
            # listing gives it — GalleryDlListing's gallery items take their Trim stream from it.
            "url_is_media": bool(entry.get("format_id") or entry.get("protocol")),
            "requested_formats": (
                [{"url": f.get("url")} for f in requested_formats if f.get("url")]
                if requested_formats else None
            ),
        }

    # Real-time status line (not part of the returned JSON) — this function's own caller
    # (GalleryDlListing.kt's runYtDlpListInfo) reads PythonRuntime.run()'s per-line callback as
    # it's printed, well before this call returns, and surfaces it in place of a static "Loading…"
    # so a long-playlist listing doesn't look stuck with no feedback.
    _ensure_preprocessed_player_cache()
    print(event("status", message="Fetching info…"), flush=True)
    sanitized_info = None
    try:
        with yt_dlp.YoutubeDL(ydl_opts) as ydl:
            info = ydl.extract_info(url, download=False)
            # The full extraction, for download() to reuse if the user goes ahead and downloads
            # this — see download()'s info_json_path. Best-effort: a failure here only means
            # the download extracts again, same as before.
            if info_cache_path and info is not None:
                try:
                    sanitized_info = ydl.sanitize_info(info)
                    os.makedirs(os.path.dirname(info_cache_path), exist_ok=True)
                    tmp = info_cache_path + ".tmp"
                    with open(tmp, "w", encoding="utf-8") as f:
                        json.dump(sanitized_info, f, separators=(",", ":"))
                    os.replace(tmp, info_cache_path)
                except Exception:
                    pass
    except Exception as e:
        return json.dumps({"error": str(e)})

    if info is None:
        return json.dumps({"error": errors.message or "no info extracted"})
    entries = info.get("entries")
    if entries is not None:
        entries = list(entries)
        print(event("status", message=f"Found {len(entries)} tracks…"), flush=True)
        result = {"entries": [_pick(e) for e in entries]}
        if limit and limit > 0:
            # Exactly as many as asked for: there may be more (a channel with exactly that many
            # just shows a "load more" that finds nothing new).
            result["has_more"] = len(entries) >= limit
        return json.dumps(result)
    picked = _pick(info)
    if picked:
        sizes = _sizes_by_quality(info, sanitized=sanitized_info)
        if sizes:
            picked["sizes_by_quality"] = sizes
        languages = _audio_languages(info)
        if languages:
            picked["audio_languages"] = languages
        picked.update(_subtitle_choices(info))
    return json.dumps(picked or {"error": errors.message or "no info extracted"})
