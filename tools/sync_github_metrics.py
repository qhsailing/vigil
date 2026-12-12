#!/usr/bin/env python3
"""Sync public GitHub release download counts and repository traffic metrics to PostHog.

Uses only the Python standard library and emits strictly anonymous, person-profile-free
events under $lib="vigil-github-sync" so Android client analytics remain completely isolated.
"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from typing import Any, Callable, Dict, Iterable, List, Optional, Sequence, Tuple

GITHUB_API_BASE = "https://api.github.com"
POSTHOG_LIB = "vigil-github-sync"
POSTHOG_USER_AGENT = "Vigil/github-sync"
MAX_BATCH_EVENTS = 25
MAX_BATCH_BYTES = 48 * 1024
HTTP_TIMEOUT_SECONDS = 15
SEMVER_RE = re.compile(r"^v?(\d+)\.(\d+)\.(\d+)(?:[-+].*)?$")

# Version milestones for Vigil release-era classification.
AUTO_UPDATE_MIN_VERSION = (1, 4, 0)
ANALYTICS_MIN_VERSION = (1, 4, 2)


def normalize_batch_endpoint(raw_url: Optional[str]) -> Optional[str]:
    """Validate and normalize an HTTPS PostHog /batch/ endpoint."""
    if not raw_url:
        return None
    if any(ord(c) < 0x20 or ord(c) == 0x7F for c in raw_url):
        return None
    trimmed = raw_url.strip()
    if not trimmed or any(ord(c) <= 0x20 or ord(c) == 0x7F for c in trimmed):
        return None
    parsed = urllib.parse.urlsplit(trimmed)
    if parsed.scheme.lower() != "https" or not parsed.hostname:
        return None
    if parsed.username or parsed.password or parsed.query or parsed.fragment:
        return None
    if parsed.port not in (None, 443):
        return None
    path = parsed.path or ""
    if path in ("", "/"):
        path = "/batch/"
    elif path == "/batch":
        path = "/batch/"
    return f"https://{parsed.hostname.lower()}{path}"


def sanitize_api_key(raw_key: Optional[str]) -> Optional[str]:
    """Accept only public PostHog project write tokens (phc_...)."""
    if not raw_key:
        return None
    if any(ord(c) < 0x20 or ord(c) == 0x7F for c in raw_key):
        return None
    trimmed = raw_key.strip()
    if len(trimmed) < 8 or len(trimmed) > 128 or not trimmed.startswith("phc_"):
        return None
    if any(ord(c) < 0x21 or ord(c) > 0x7E for c in trimmed):
        return None
    return trimmed


def parse_semver_tuple(tag_name: Optional[str]) -> Optional[Tuple[int, int, int]]:
    if not tag_name:
        return None
    m = SEMVER_RE.match(tag_name.strip())
    if not m:
        return None
    return int(m.group(1)), int(m.group(2)), int(m.group(3))


def classify_release_era(tag_name: Optional[str]) -> Tuple[str, bool, bool]:
    """Return (era, has_auto_update, has_analytics) for a release tag."""
    ver = parse_semver_tuple(tag_name)
    if ver is None:
        return "unknown", False, False
    has_auto_update = ver >= AUTO_UPDATE_MIN_VERSION
    has_analytics = ver >= ANALYTICS_MIN_VERSION
    if has_analytics:
        return "analytics_enabled", True, True
    if has_auto_update:
        return "auto_update_only", True, False
    return "pre_autoupdate", False, False


def count_release_apk_downloads(release: Dict[str, Any]) -> int:
    """Count APK downloads for a release, falling back to all assets if no APK asset exists."""
    assets = release.get("assets") or []
    apk_assets = [
        a for a in assets
        if isinstance(a, dict) and str(a.get("name", "")).lower().endswith(".apk")
    ]
    target = apk_assets if apk_assets else [a for a in assets if isinstance(a, dict)]
    total = 0
    for asset in target:
        try:
            total += max(0, int(asset.get("download_count") or 0))
        except (TypeError, ValueError):
            continue
    return total


def deterministic_event_uuid(repo: str, day: str, event: str, key: str) -> str:
    return str(uuid.uuid5(uuid.NAMESPACE_URL, f"{POSTHOG_LIB}:{repo}:{day}:{event}:{key}"))


def build_posthog_events(
    repo: str,
    repo_info: Dict[str, Any],
    releases: Sequence[Dict[str, Any]],
    traffic_views: Optional[Dict[str, Any]] = None,
    snapshot_date: Optional[str] = None,
    synced_at: Optional[str] = None,
) -> List[Dict[str, Any]]:
    """Build deterministic, idempotent PostHog events from GitHub API responses."""
    now_utc = dt.datetime.now(dt.timezone.utc).replace(microsecond=0)
    day = snapshot_date or now_utc.strftime("%Y-%m-%d")
    sync_iso = synced_at or now_utc.strftime("%Y-%m-%dT%H:%M:%SZ")
    distinct_id = f"github-repo:{repo}"

    published_releases = [
        r for r in releases
        if isinstance(r, dict) and not r.get("draft") and r.get("tag_name")
    ]

    total_downloads = 0
    pre_autoupdate_downloads = 0
    auto_update_only_downloads = 0
    analytics_era_downloads = 0
    latest_tag = ""
    latest_tag_downloads = 0

    release_events: List[Dict[str, Any]] = []
    for rel in published_releases:
        tag = str(rel["tag_name"]).strip()
        is_prerelease = bool(rel.get("prerelease"))
        published_at = str(rel.get("published_at") or rel.get("created_at") or "")
        published_date = published_at[:10] if len(published_at) >= 10 else ""
        dl = count_release_apk_downloads(rel)
        era, has_auto_update, has_analytics = classify_release_era(tag)

        total_downloads += dl
        if era == "pre_autoupdate":
            pre_autoupdate_downloads += dl
        elif era == "auto_update_only":
            auto_update_only_downloads += dl
        elif era == "analytics_enabled":
            analytics_era_downloads += dl

        if not latest_tag and not is_prerelease:
            latest_tag = tag
            latest_tag_downloads = dl

        release_events.append({
            "event": "github_release_downloads",
            "distinct_id": distinct_id,
            "uuid": deterministic_event_uuid(repo, day, "github_release_downloads", f"{tag}:{dl}"),
            "timestamp": sync_iso,
            "properties": {
                "$process_person_profile": False,
                "$ip": "0.0.0.0",
                "$lib": POSTHOG_LIB,
                "repo": repo,
                "snapshot_date": day,
                "synced_at": sync_iso,
                "tag": tag,
                "published_date": published_date,
                "is_prerelease": is_prerelease,
                "era": era,
                "has_auto_update": has_auto_update,
                "has_analytics": has_analytics,
                "download_count": dl,
            },
        })

    if not latest_tag and published_releases:
        latest_tag = str(published_releases[0]["tag_name"]).strip()
        latest_tag_downloads = count_release_apk_downloads(published_releases[0])

    stars = int(repo_info.get("stargazers_count") or 0)
    forks = int(repo_info.get("forks_count") or 0)
    watchers = int(repo_info.get("subscribers_count") or 0)
    open_issues = int(repo_info.get("open_issues_count") or 0)

    snapshot_props: Dict[str, Any] = {
        "$process_person_profile": False,
        "$ip": "0.0.0.0",
        "$lib": POSTHOG_LIB,
        "repo": repo,
        "snapshot_date": day,
        "synced_at": sync_iso,
        "total_release_downloads": total_downloads,
        "pre_autoupdate_downloads": pre_autoupdate_downloads,
        "auto_update_only_downloads": auto_update_only_downloads,
        "pre_analytics_downloads": pre_autoupdate_downloads + auto_update_only_downloads,
        "analytics_era_downloads": analytics_era_downloads,
        "release_count": len(published_releases),
        "latest_tag": latest_tag,
        "latest_tag_downloads": latest_tag_downloads,
        "stars": stars,
        "forks": forks,
        "watchers": watchers,
        "open_issues": open_issues,
        "traffic_available": traffic_views is not None,
    }

    traffic_events: List[Dict[str, Any]] = []
    traffic_key = "no_traffic"
    if isinstance(traffic_views, dict):
        v_count = int(traffic_views.get("count") or 0)
        v_uniques = int(traffic_views.get("uniques") or 0)
        snapshot_props["views_14d_count"] = v_count
        snapshot_props["views_14d_uniques"] = v_uniques
        traffic_key = f"{v_count}:{v_uniques}"
        for item in traffic_views.get("views") or []:
            if not isinstance(item, dict):
                continue
            raw_ts = str(item.get("timestamp") or "")
            if len(raw_ts) < 10:
                continue
            traffic_day = raw_ts[:10]
            day_views = int(item.get("count") or 0)
            day_uniques = int(item.get("uniques") or 0)
            traffic_events.append({
                "event": "github_traffic_daily",
                "distinct_id": distinct_id,
                "uuid": deterministic_event_uuid(
                    repo, traffic_day, "github_traffic_daily", f"{day_views}:{day_uniques}"
                ),
                "timestamp": sync_iso,
                "properties": {
                    "$process_person_profile": False,
                    "$ip": "0.0.0.0",
                    "$lib": POSTHOG_LIB,
                    "repo": repo,
                    "snapshot_date": day,
                    "synced_at": sync_iso,
                    "traffic_date": traffic_day,
                    "views_count": day_views,
                    "views_uniques": day_uniques,
                },
            })

    summary_event = {
        "event": "github_metrics_snapshot",
        "distinct_id": distinct_id,
        "uuid": deterministic_event_uuid(
            repo,
            day,
            "github_metrics_snapshot",
            f"{total_downloads}:{latest_tag}:{stars}:{forks}:{traffic_key}",
        ),
        "timestamp": sync_iso,
        "properties": snapshot_props,
    }

    return [summary_event] + release_events + traffic_events


def chunk_posthog_batches(
    api_key: str,
    events: Sequence[Dict[str, Any]],
    max_events: int = MAX_BATCH_EVENTS,
    max_bytes: int = MAX_BATCH_BYTES,
) -> List[bytes]:
    """Encode events into UTF-8 JSON /batch/ payloads bounded by event count and byte size."""
    batches: List[bytes] = []
    current: List[Dict[str, Any]] = []

    def encode(items: Sequence[Dict[str, Any]]) -> bytes:
        payload = {
            "api_key": api_key,
            "historical_migration": False,
            "batch": list(items),
        }
        return json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")

    for ev in events:
        candidate = current + [ev]
        encoded = encode(candidate)
        if current and (len(candidate) > max_events or len(encoded) > max_bytes):
            batches.append(encode(current))
            current = [ev]
        else:
            current = candidate

    if current:
        batches.append(encode(current))
    return batches


def github_get_json(url: str, token: Optional[str]) -> Tuple[int, Any, Dict[str, str]]:
    headers = {
        "Accept": "application/vnd.github+json",
        "X-GitHub-Api-Version": "2022-11-28",
        "User-Agent": POSTHOG_USER_AGENT,
    }
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(url, headers=headers, method="GET")
    try:
        with urllib.request.urlopen(req, timeout=HTTP_TIMEOUT_SECONDS) as resp:
            body = resp.read().decode("utf-8")
            resp_headers = {k.lower(): v for k, v in resp.headers.items()}
            return resp.status, json.loads(body), resp_headers
    except urllib.error.HTTPError as err:
        return err.code, None, {k.lower(): v for k, v in err.headers.items()}


def parse_next_link(link_header: Optional[str]) -> Optional[str]:
    if not link_header:
        return None
    for part in link_header.split(","):
        segments = [s.strip() for s in part.split(";")]
        if len(segments) >= 2 and 'rel="next"' in segments[1:]:
            url = segments[0]
            if url.startswith("<") and url.endswith(">"):
                return url[1:-1]
    return None


def fetch_github_data(
    repo: str,
    token: Optional[str],
    getter: Callable[[str, Optional[str]], Tuple[int, Any, Dict[str, str]]] = github_get_json,
) -> Tuple[Dict[str, Any], List[Dict[str, Any]], Optional[Dict[str, Any]]]:
    status, repo_info, _ = getter(f"{GITHUB_API_BASE}/repos/{repo}", token)
    if status != 200 or not isinstance(repo_info, dict):
        raise RuntimeError(f"Failed to fetch repo metadata for {repo}: HTTP {status}")

    releases: List[Dict[str, Any]] = []
    next_url: Optional[str] = f"{GITHUB_API_BASE}/repos/{repo}/releases?per_page=100"
    pages = 0
    while next_url and pages < 20:
        pages += 1
        rel_status, page_data, headers = getter(next_url, token)
        if rel_status != 200 or not isinstance(page_data, list):
            raise RuntimeError(f"Failed to fetch releases page {pages} for {repo}: HTTP {rel_status}")
        releases.extend(page_data)
        next_url = parse_next_link(headers.get("link"))

    traffic_views: Optional[Dict[str, Any]] = None
    if token:
        t_status, t_data, _ = getter(f"{GITHUB_API_BASE}/repos/{repo}/traffic/views", token)
        if t_status == 200 and isinstance(t_data, dict):
            traffic_views = t_data
        elif t_status in (401, 403, 404):
            # Default GITHUB_TOKEN lacks push/administration permission for traffic endpoints; skip gracefully.
            print(
                f"Note: /traffic/views returned HTTP {t_status}; skipping repository traffic metrics.",
                file=sys.stderr,
            )
        else:
            print(
                f"Warning: /traffic/views returned HTTP {t_status}; skipping repository traffic metrics.",
                file=sys.stderr,
            )

    return repo_info, releases, traffic_views


def post_batch(endpoint: str, payload: bytes, retries: int = 2) -> int:
    headers = {
        "Content-Type": "application/json; charset=utf-8",
        "Accept": "application/json",
        "User-Agent": POSTHOG_USER_AGENT,
    }
    last_error: Optional[Exception] = None
    for attempt in range(retries + 1):
        req = urllib.request.Request(endpoint, data=payload, headers=headers, method="POST")
        try:
            with urllib.request.urlopen(req, timeout=HTTP_TIMEOUT_SECONDS) as resp:
                return resp.status
        except urllib.error.HTTPError as err:
            if err.code in (408, 429) or 500 <= err.code <= 599:
                last_error = err
                if attempt < retries:
                    time.sleep(1.5 * (attempt + 1))
                    continue
            raise RuntimeError(f"PostHog ingestion failed with HTTP {err.code}") from err
        except urllib.error.URLError as err:
            last_error = err
            if attempt < retries:
                time.sleep(1.5 * (attempt + 1))
                continue
            raise RuntimeError(f"PostHog ingestion network error: {err.reason}") from err
    raise RuntimeError(f"PostHog ingestion failed after retries: {last_error}")


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="Sync GitHub release & traffic metrics to PostHog.")
    parser.add_argument(
        "--repo",
        default=os.environ.get("GITHUB_REPOSITORY", "qhsailing/vigil"),
        help="GitHub repository in owner/name format (default: GITHUB_REPOSITORY or qhsailing/vigil).",
    )
    parser.add_argument(
        "--dry-run",
        action="store_true",
        help="Fetch GitHub metrics and print a summary without sending to PostHog.",
    )
    parser.add_argument(
        "--skip-if-unconfigured",
        action="store_true",
        help="Exit 0 cleanly when VIGIL_POSTHOG_ENDPOINT or VIGIL_POSTHOG_API_KEY is unset.",
    )
    args = parser.parse_args(argv)

    endpoint_raw = os.environ.get("VIGIL_POSTHOG_ENDPOINT")
    api_key_raw = os.environ.get("VIGIL_POSTHOG_API_KEY")
    endpoint = normalize_batch_endpoint(endpoint_raw)
    api_key = sanitize_api_key(api_key_raw)

    if not args.dry_run:
        if not endpoint_raw and not api_key_raw and args.skip_if_unconfigured:
            print("PostHog analytics secrets are not configured; skipping GitHub metrics sync.")
            return 0
        if not endpoint or not api_key:
            print(
                "Error: VIGIL_POSTHOG_ENDPOINT (https://...) and VIGIL_POSTHOG_API_KEY (phc_...) must both be valid.",
                file=sys.stderr,
            )
            return 1

    token = os.environ.get("METRICS_GITHUB_TOKEN") or os.environ.get("GITHUB_TOKEN") or None
    repo_info, releases, traffic_views = fetch_github_data(args.repo, token)
    events = build_posthog_events(args.repo, repo_info, releases, traffic_views)

    summary = events[0]["properties"]
    print(
        f"Prepared {len(events)} PostHog events for {args.repo} on {summary['snapshot_date']}: "
        f"total_downloads={summary['total_release_downloads']}, "
        f"releases={summary['release_count']}, "
        f"latest={summary['latest_tag']}({summary['latest_tag_downloads']}), "
        f"stars={summary['stars']}, "
        f"traffic_available={summary['traffic_available']}"
    )

    if args.dry_run:
        return 0

    assert endpoint is not None and api_key is not None
    batches = chunk_posthog_batches(api_key, events)
    for idx, payload in enumerate(batches, start=1):
        status = post_batch(endpoint, payload)
        print(f"Sent batch {idx}/{len(batches)} ({len(payload)} bytes): HTTP {status}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
