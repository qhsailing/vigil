import json
import os
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import sync_github_metrics as mod


class SyncGitHubMetricsTest(unittest.TestCase):
    def test_endpoint_and_api_key_validation(self):
        self.assertEqual(
            mod.normalize_batch_endpoint("https://us.i.posthog.com"),
            "https://us.i.posthog.com/batch/",
        )
        self.assertEqual(
            mod.normalize_batch_endpoint("https://Analytics.Example.com/batch"),
            "https://analytics.example.com/batch/",
        )
        self.assertIsNone(mod.normalize_batch_endpoint("http://us.i.posthog.com/batch/"))
        self.assertIsNone(mod.normalize_batch_endpoint("https://us.i.posthog.com/batch/?a=1"))
        self.assertIsNone(mod.normalize_batch_endpoint(""))

        self.assertEqual(mod.sanitize_api_key("phc_validToken123"), "phc_validToken123")
        self.assertIsNone(mod.sanitize_api_key("phx_privateKey123"))
        self.assertIsNone(mod.sanitize_api_key("short"))

    def test_release_era_classification(self):
        self.assertEqual(mod.classify_release_era("v1.0.0"), ("pre_autoupdate", False, False))
        self.assertEqual(mod.classify_release_era("v1.3.0"), ("pre_autoupdate", False, False))
        self.assertEqual(mod.classify_release_era("v1.4.0"), ("auto_update_only", True, False))
        self.assertEqual(mod.classify_release_era("v1.4.1"), ("auto_update_only", True, False))
        self.assertEqual(mod.classify_release_era("v1.4.2"), ("analytics_enabled", True, True))
        self.assertEqual(mod.classify_release_era("v1.4.3-rc.1"), ("analytics_enabled", True, True))
        self.assertEqual(mod.classify_release_era("v2.0.0"), ("analytics_enabled", True, True))
        self.assertEqual(mod.classify_release_era("nightly"), ("unknown", False, False))

    def test_build_events_deterministic_and_isolated(self):
        repo_info = {
            "stargazers_count": 12,
            "forks_count": 1,
            "subscribers_count": 3,
            "open_issues_count": 2,
        }
        releases = [
            {
                "tag_name": "v1.4.3",
                "draft": False,
                "prerelease": False,
                "published_at": "2026-12-10T19:28:21Z",
                "assets": [
                    {"name": "Vigil.apk", "download_count": 19},
                    {"name": "checksums.txt", "download_count": 99},
                ],
            },
            {
                "tag_name": "v1.4.1",
                "draft": False,
                "prerelease": False,
                "published_at": "2026-12-10T07:42:44Z",
                "assets": [{"name": "Vigil.apk", "download_count": 21}],
            },
            {
                "tag_name": "v1.1.2",
                "draft": False,
                "prerelease": False,
                "published_at": "2026-12-04T13:16:04Z",
                "assets": [{"name": "Vigil.apk", "download_count": 165}],
            },
            {
                "tag_name": "v1.5.0-draft",
                "draft": True,
                "prerelease": True,
                "published_at": "2026-12-11T00:00:00Z",
                "assets": [{"name": "Vigil.apk", "download_count": 100}],
            },
        ]
        traffic = {
            "count": 150,
            "uniques": 42,
            "views": [
                {"timestamp": "2026-12-10T00:00:00Z", "count": 50, "uniques": 20},
                {"timestamp": "2026-12-11T00:00:00Z", "count": 100, "uniques": 22},
            ],
        }

        events1 = mod.build_posthog_events(
            "qhsailing/vigil", repo_info, releases, traffic, "2026-12-11", "2026-12-11T08:00:00Z"
        )
        events2 = mod.build_posthog_events(
            "qhsailing/vigil", repo_info, releases, traffic, "2026-12-11", "2026-12-11T12:00:00Z"
        )

        # Idempotent deterministic UUIDs when counts are unchanged on the same day
        self.assertEqual([e["uuid"] for e in events1], [e["uuid"] for e in events2])

        # Updated download count later the same day produces a distinct UUID so PostHog ingests the fresher count
        releases_updated = [dict(r) for r in releases]
        releases_updated[0] = dict(releases[0], assets=[{"name": "Vigil.apk", "download_count": 25}])
        events3 = mod.build_posthog_events(
            "qhsailing/vigil", repo_info, releases_updated, traffic, "2026-12-11", "2026-12-11T13:00:00Z"
        )
        self.assertNotEqual(events1[0]["uuid"], events3[0]["uuid"])
        self.assertNotEqual(events1[1]["uuid"], events3[1]["uuid"])
        # Unchanged release keeps same UUID
        self.assertEqual(events1[2]["uuid"], events3[2]["uuid"])
        # 1 summary + 3 published releases (draft skipped) + 2 traffic days
        self.assertEqual(len(events1), 6)

        summary = events1[0]
        self.assertEqual(summary["event"], "github_metrics_snapshot")
        props = summary["properties"]
        self.assertEqual(props["$lib"], "vigil-github-sync")
        self.assertFalse(props["$process_person_profile"])
        self.assertEqual(props["$ip"], "0.0.0.0")
        # APK downloads only (ignores checksums.txt and draft release)
        self.assertEqual(props["total_release_downloads"], 205)
        self.assertEqual(props["pre_autoupdate_downloads"], 165)
        self.assertEqual(props["auto_update_only_downloads"], 21)
        self.assertEqual(props["pre_analytics_downloads"], 186)
        self.assertEqual(props["analytics_era_downloads"], 19)
        self.assertEqual(props["latest_tag"], "v1.4.3")
        self.assertEqual(props["latest_tag_downloads"], 19)
        self.assertEqual(props["views_14d_count"], 150)
        self.assertEqual(props["views_14d_uniques"], 42)
        self.assertTrue(props["traffic_available"])

        # All events stay isolated from vigil-android
        for ev in events1:
            self.assertEqual(ev["properties"]["$lib"], "vigil-github-sync")
            self.assertFalse(ev["properties"]["$process_person_profile"])
            self.assertEqual(ev["properties"]["$ip"], "0.0.0.0")

    def test_fetch_github_data_gracefully_skips_403_traffic_and_paginates(self):
        calls = []

        def fake_getter(url, token):
            calls.append(url)
            if url.endswith("/repos/qhsailing/vigil"):
                return 200, {"stargazers_count": 12}, {}
            if "releases?per_page=100" in url:
                return (
                    200,
                    [{"tag_name": "v1.4.3", "assets": []}],
                    {"link": '<https://api.github.com/repos/qhsailing/vigil/releases?page=2>; rel="next"'},
                )
            if "releases?page=2" in url:
                return 200, [{"tag_name": "v1.0.0", "assets": []}], {}
            if url.endswith("/traffic/views"):
                return 403, None, {}
            raise AssertionError(f"Unexpected URL: {url}")

        repo_info, releases, traffic = mod.fetch_github_data("qhsailing/vigil", "tok", getter=fake_getter)
        self.assertEqual(repo_info["stargazers_count"], 12)
        self.assertEqual([r["tag_name"] for r in releases], ["v1.4.3", "v1.0.0"])
        self.assertIsNone(traffic)
        self.assertEqual(len(calls), 4)

    def test_chunk_posthog_batches_respects_size_and_count_limits(self):
        events = [
            {"event": "github_release_downloads", "distinct_id": "d", "properties": {"tag": f"v1.0.{i}"}}
            for i in range(10)
        ]
        batches = mod.chunk_posthog_batches("phc_testKey123", events, max_events=4, max_bytes=48 * 1024)
        self.assertEqual(len(batches), 3)
        decoded_counts = [len(json.loads(b.decode("utf-8"))["batch"]) for b in batches]
        self.assertEqual(decoded_counts, [4, 4, 2])


if __name__ == "__main__":
    unittest.main()
