import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
import xml.etree.ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import _smoke_common
import check_direct_access
import check_gms_connection
import gradle_retry


def make_nodes(*specs):
    return [ET.Element('node', spec) for spec in specs]


class SmokeRecoveryTests(unittest.TestCase):
    def setUp(self):
        self.addCleanup(check_direct_access.lines.clear)
        self.addCleanup(check_gms_connection.lines.clear)

    def test_dump_ui_nodes_rejects_stale_xml_when_dump_prints_error_with_exit_zero(self):
        calls = {'dump': 0, 'rm': 0}

        def fake_adb(*args, **kwargs):
            if args[:2] == ('shell', 'rm'):
                calls['rm'] += 1
                return ''
            if args[:2] == ('shell', 'uiautomator'):
                calls['dump'] += 1
                if calls['dump'] == 1:
                    return 'ERROR: null root node returned by UiTestAutomationBridge.'
                return 'UI hierchary dumped to: /data/local/tmp/ui.xml'
            if args[:2] == ('shell', 'cat'):
                if calls['dump'] == 1:
                    # Simulate a stale file that would falsely pass if dump output were ignored.
                    return '<hierarchy><node package="com.google.android.gms" text="Server: Connected" /></hierarchy>'
                return '<hierarchy><node package="com.vigil.app" text="Fresh" /></hierarchy>'
            return ''

        with mock.patch.object(_smoke_common.time, 'sleep'):
            result = _smoke_common.dump_ui_nodes(fake_adb, '/data/local/tmp/ui.xml', retries=3)
        self.assertEqual(calls['rm'], 2)
        self.assertEqual(calls['dump'], 2)
        self.assertEqual(result[0].get('text'), 'Fresh')

    def test_direct_access_nodes_retries_and_raises_when_exhausted(self):
        calls = {'count': 0}

        def fake_adb(*args, **kwargs):
            if args[:2] == ('shell', 'uiautomator'):
                calls['count'] += 1
                raise subprocess.CalledProcessError(1, 'adb', 'ERROR: could not get idle state.')
            return ''

        with mock.patch.object(check_direct_access, 'adb', side_effect=fake_adb), \
             mock.patch.object(_smoke_common.time, 'sleep'):
            with self.assertRaises(subprocess.CalledProcessError):
                check_direct_access.nodes(retries=3)
        self.assertEqual(calls['count'], 3)

    def test_direct_access_nodes_writes_artifact_after_retry_recovery(self):
        calls = {'dump': 0}

        def fake_adb(*args, **kwargs):
            if args[:2] == ('shell', 'uiautomator'):
                calls['dump'] += 1
                if calls['dump'] == 1:
                    raise subprocess.CalledProcessError(1, 'adb', 'ERROR: could not get idle state.')
                return 'UI hierchary dumped to: /data/local/tmp/fcmguard-direct-ui.xml'
            if args[:2] == ('shell', 'cat'):
                if calls['dump'] == 2:
                    return '<broken'
                return '<hierarchy><node package="com.vigil.app" text="OK" /></hierarchy>'
            return ''

        with tempfile.TemporaryDirectory() as td:
            old_cwd = Path.cwd()
            try:
                os.chdir(td)
                with mock.patch.object(check_direct_access, 'adb', side_effect=fake_adb), \
                     mock.patch.object(_smoke_common.time, 'sleep'):
                    result = check_direct_access.nodes(retries=3)
                self.assertTrue((Path(td) / 'artifacts/direct-access-ui.xml').is_file())
            finally:
                os.chdir(old_cwd)
        self.assertEqual(calls['dump'], 3)
        self.assertEqual(result[0].get('package'), 'com.vigil.app')

    def test_direct_access_compare_throttles_relaunch_and_preserves_live_tile_session(self):
        adb_calls = []

        def fake_adb(*args, **kwargs):
            adb_calls.append(args)
            return ''

        gms_missing = make_nodes({'package': 'com.android.launcher3', 'text': 'Home'})
        gms_ready = make_nodes({'package': 'com.google.android.gms', 'text': 'Server: Connected'})
        vigil_ready = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: Connected'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': 'Last checked: 12/8/26, 1:19 AM\nSession uptime: 2:10:18'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/diagBtn', 'text': 'Open FCM diagnostics'},
        )
        qs_not_expanded = make_nodes({'package': 'com.vigil.app', 'text': 'Vigil'})
        qs_stale = make_nodes({'package': 'com.android.systemui', 'content-desc': 'FCM · Unknown'})
        qs_ready = make_nodes({'package': 'com.android.systemui', 'content-desc': 'FCM · Connected'})

        node_sequence = [
            gms_missing,      # t=0: throttled (<5s since launch)
            gms_missing,      # t=6: triggers relaunch
            gms_ready,        # GMS ready
            vigil_ready,      # main() -> ensure_connection_tab()
            vigil_ready,      # dashboard() -> OK
            qs_not_expanded,  # t=12: throttled (<5s since initial expand)
            qs_not_expanded,  # t=18: triggers expand-settings retry
            qs_stale,         # SystemUI visible, waiting for live update without collapse
            qs_ready,         # tile updated live -> OK
        ]
        clock = {'t': 0.0}

        def fake_sleep(seconds):
            clock['t'] += 6.0 if seconds >= 1 else seconds

        with mock.patch.object(check_direct_access, 'adb', side_effect=fake_adb), \
             mock.patch.object(check_direct_access, 'nodes', side_effect=node_sequence), \
             mock.patch.object(check_direct_access.time, 'monotonic', side_effect=lambda: clock['t']), \
             mock.patch.object(check_direct_access.time, 'sleep', side_effect=fake_sleep):
            check_direct_access.compare('Reboot check', 'Connected', timeout=120)

        gms_launches = [c for c in adb_calls if c == ('shell', 'am', 'start', '-W', '-n', 'com.google.android.gms/.gcm.GcmDiagnostics')]
        self.assertEqual(len(gms_launches), 2)
        expands = [c for c in adb_calls if c == ('shell', 'cmd', 'statusbar', 'expand-settings')]
        self.assertEqual(len(expands), 2)
        # Only collapse before GMS launches (2), main() (1), and after tile verification (1); never during tile polling.
        collapses = [c for c in adb_calls if c == ('shell', 'cmd', 'statusbar', 'collapse')]
        self.assertEqual(len(collapses), 4)

    def test_direct_access_dashboard_validates_direct_and_revoked_node_contracts(self):
        diag_btn = {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/diagBtn', 'text': 'Open FCM diagnostics'}
        connected_single = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: Connected'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': 'Last checked: 12/8/26, 1:19\u202fAM'},
            diag_btn,
        )
        connected_24h_locale = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: Connected'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': 'Last checked: 08/12/2026, 13:19\nSession uptime: 03:27'},
            diag_btn,
        )
        connected_with_uptime = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: Connected'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': 'Last checked: 12/8/26, 1:19 AM\nSession uptime: 2:10:18'},
            diag_btn,
        )
        connected_observer_limited = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: Connected'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': 'Last checked: Dec 8, 2026, 1:19 AM'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/evidenceText', 'text': _smoke_common.OBSERVER_LIMITED_HINT},
            diag_btn,
        )
        disconnected_clean = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: Disconnected'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': 'Last checked: 12/8/26, 1:20 AM'},
            diag_btn,
        )
        disconnected_leaking_uptime = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: Disconnected'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': 'Last checked: 12/8/26, 1:20 AM\nSession uptime: 2:10:18'},
            diag_btn,
        )
        disconnected_inline_uptime = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: Disconnected'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': 'Last checked: 12/8/26, 1:20 AM Session uptime: 2:10:18'},
            diag_btn,
        )
        placeholder_timestamp = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: Connected'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': 'Last checked: placeholder'},
            diag_btn,
        )
        zero_date_timestamp = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: Connected'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': 'Last checked: 00/00/00, 00:00'},
            diag_btn,
        )
        invalid_uptime = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: Connected'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': 'Last checked: 12/8/26, 1:19 AM\nSession uptime: unknown'},
            diag_btn,
        )
        out_of_range_uptime = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: Connected'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': 'Last checked: 12/8/26, 1:19 AM\nSession uptime: 1:99:99'},
            diag_btn,
        )
        network_probe_only = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: Connected'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': _smoke_common.CONNECTION_ACCESS_HINT},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/networkText', 'text': 'Last check: 12/8/26, 1:19 AM'},
            diag_btn,
        )
        connected_with_error_evidence = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: Connected'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': 'Last checked: 12/8/26, 1:19 AM'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/evidenceText', 'text': 'System blocked the FCM read'},
            diag_btn,
        )
        revoked_clean = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: unknown'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': _smoke_common.CONNECTION_ACCESS_HINT},
            diag_btn,
        )
        revoked_stale_timestamp = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: unknown'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': 'Last checked: 12/8/26, 1:19 AM'},
            diag_btn,
        )
        revoked_stale_stability = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: unknown'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': _smoke_common.CONNECTION_ACCESS_HINT},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/stabilityText', 'text': 'Last 24 hours'},
            diag_btn,
        )
        revoked_stale_stability_card_only = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: unknown'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': _smoke_common.CONNECTION_ACCESS_HINT},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/stabilityCard', 'text': ''},
            diag_btn,
        )
        revoked_stale_drops_value = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: unknown'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': _smoke_common.CONNECTION_ACCESS_HINT},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/stabilityDropsValue', 'text': '2'},
            diag_btn,
        )
        revoked_stale_delay_value = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: unknown'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': _smoke_common.CONNECTION_ACCESS_HINT},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/stabilityDelayValue', 'text': '27m 41s'},
            diag_btn,
        )
        revoked_stale_reason_text = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: unknown'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': _smoke_common.CONNECTION_ACCESS_HINT},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/stabilityReasonText', 'text': 'Main disconnect reason: Connection closed'},
            diag_btn,
        )
        revoked_stale_guidance_text = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: unknown'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': _smoke_common.CONNECTION_ACCESS_HINT},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/stabilityGuidanceText', 'text': 'Tip: Check Environment below.'},
            diag_btn,
        )

        with mock.patch.object(check_direct_access, 'swipe_small') as swipe_mock:
            for ui_nodes, state, direct, expected in (
                (connected_single, 'Connected', True, True),
                (connected_24h_locale, 'Connected', True, True),
                (connected_with_uptime, 'Connected', True, True),
                (connected_observer_limited, 'Connected', True, True),
                (disconnected_clean, 'Disconnected', True, True),
                (disconnected_leaking_uptime, 'Disconnected', True, False),
                (disconnected_inline_uptime, 'Disconnected', True, False),
                (placeholder_timestamp, 'Connected', True, False),
                (zero_date_timestamp, 'Connected', True, False),
                (invalid_uptime, 'Connected', True, False),
                (out_of_range_uptime, 'Connected', True, False),
                (network_probe_only, 'Connected', True, False),
                (connected_with_error_evidence, 'Connected', True, False),
                (revoked_clean, 'Unknown', False, True),
                (revoked_stale_timestamp, 'Unknown', False, False),
                (revoked_stale_stability, 'Unknown', False, False),
                (revoked_stale_stability_card_only, 'Unknown', False, False),
                (revoked_stale_drops_value, 'Unknown', False, False),
                (revoked_stale_delay_value, 'Unknown', False, False),
                (revoked_stale_reason_text, 'Unknown', False, False),
                (revoked_stale_guidance_text, 'Unknown', False, False),
            ):
                with mock.patch.object(check_direct_access, 'nodes', return_value=ui_nodes):
                    self.assertEqual(check_direct_access.dashboard(state, direct), expected)
            swipe_mock.assert_not_called()

    def test_direct_access_dashboard_rereads_headline_after_swipe_and_requires_full_card_viewport(self):
        first_connected_partial = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: Connected'},
        )
        second_disconnected_full = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: Disconnected'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': 'Last checked: 12/8/26, 1:20 AM'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/diagBtn', 'text': 'Open FCM diagnostics'},
        )
        with mock.patch.object(check_direct_access, 'swipe_small') as swipe_mock, \
             mock.patch.object(check_direct_access, 'nodes', side_effect=[first_connected_partial, second_disconnected_full]):
            self.assertFalse(check_direct_access.dashboard('Connected', True))
            swipe_mock.assert_called_once()

        truncated_unknown = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: unknown'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': _smoke_common.CONNECTION_ACCESS_HINT},
        )
        recovered_unknown = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: unknown'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': _smoke_common.CONNECTION_ACCESS_HINT},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/diagBtn', 'text': 'Open FCM diagnostics'},
        )
        with mock.patch.object(check_direct_access, 'swipe_small') as swipe_mock, \
             mock.patch.object(check_direct_access, 'nodes', side_effect=[truncated_unknown, truncated_unknown, truncated_unknown, truncated_unknown]):
            self.assertFalse(check_direct_access.dashboard('Unknown', False))
            self.assertEqual(swipe_mock.call_count, 3)

        with mock.patch.object(check_direct_access, 'swipe_small') as swipe_mock, \
             mock.patch.object(check_direct_access, 'nodes', side_effect=[truncated_unknown, recovered_unknown]):
            self.assertTrue(check_direct_access.dashboard('Unknown', False))
            swipe_mock.assert_called_once()

        # Short viewport where 24h stability card pushes diagBtn below fold across multiple small scrolls:
        # headline may scroll off top while locating diagBtn, and lower-card checks run on every frame.
        short_viewport_top = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: Connected'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': 'Last checked: 12/8/26, 1:19 AM\nSession uptime: 2:10:18'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/stabilityCard', 'text': ''},
        )
        short_viewport_middle = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/stabilityCard', 'text': ''},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/stabilityDropsValue', 'text': '0'},
        )
        short_viewport_bottom = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': 'Last checked: 12/8/26, 1:19 AM\nSession uptime: 2:10:18'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/stabilityDropsValue', 'text': '0'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/diagBtn', 'text': 'Open FCM diagnostics'},
        )
        with mock.patch.object(check_direct_access, 'swipe_small') as swipe_mock, \
             mock.patch.object(check_direct_access, 'nodes', side_effect=[short_viewport_top, short_viewport_middle, short_viewport_bottom]):
            self.assertTrue(check_direct_access.dashboard('Connected', True))
            self.assertEqual(swipe_mock.call_count, 2)

        short_viewport_middle_conflict = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: Disconnected'},
        )
        with mock.patch.object(check_direct_access, 'swipe_small') as swipe_mock, \
             mock.patch.object(check_direct_access, 'nodes', side_effect=[short_viewport_top, short_viewport_middle_conflict]):
            self.assertFalse(check_direct_access.dashboard('Connected', True))
            swipe_mock.assert_called_once()

        short_viewport_bottom_leaked_stability = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/stabilityDropsValue', 'text': '3'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/diagBtn', 'text': 'Open FCM diagnostics'},
        )
        with mock.patch.object(check_direct_access, 'swipe_small') as swipe_mock, \
             mock.patch.object(check_direct_access, 'nodes', side_effect=[truncated_unknown, short_viewport_bottom_leaked_stability]):
            self.assertFalse(check_direct_access.dashboard('Unknown', False))
            swipe_mock.assert_called_once()

    def test_gms_connection_expect_recovers_from_helper_timeout_and_unknown_ui(self):
        launches = []
        helper_results = iter([
            subprocess.TimeoutExpired('adb', 20),
            'CONNECTED',
            'CONNECTED',
            'CONNECTED',
            'CONNECTED',
            'CONNECTED',
        ])
        ui_values = iter(['UNKNOWN', 'UNKNOWN', 'CONNECTED'])

        def fake_helper():
            val = next(helper_results)
            if isinstance(val, Exception):
                raise val
            return val

        with mock.patch.object(check_gms_connection, 'helper', side_effect=fake_helper), \
             mock.patch.object(check_gms_connection, 'diagnostic_ui', side_effect=lambda: next(ui_values)), \
             mock.patch.object(check_gms_connection, 'launch_diagnostics', side_effect=lambda: launches.append(1)), \
             mock.patch.object(check_gms_connection.time, 'sleep'):
            check_gms_connection.expect('Online', 'CONNECTED', timeout=90)

        self.assertEqual(len(launches), 1)

    def test_gms_connection_diagnostic_ui_handles_transient_adb_error(self):
        with mock.patch.object(check_gms_connection, 'adb', side_effect=subprocess.CalledProcessError(1, 'adb')):
            self.assertEqual(check_gms_connection.diagnostic_ui(), 'UNKNOWN')

    def test_dismiss_system_anr_closes_unrelated_launcher_anr_and_protects_vigil(self):
        taps = []

        def fake_adb(*args):
            taps.append(args)
            return ''

        launcher_anr = make_nodes(
            {'package': 'android', 'resource-id': 'android:id/alertTitle', 'text': "Pixel Launcher isn't responding"},
            {'package': 'android', 'resource-id': 'android:id/aerr_close', 'text': 'Close app', 'bounds': '[100,200][300,260]'},
        )
        self.assertTrue(_smoke_common.dismiss_system_anr(fake_adb, launcher_anr))
        self.assertEqual(taps, [('shell', 'input', 'tap', '200', '230')])

        taps.clear()
        vigil_anr = make_nodes(
            {'package': 'android', 'resource-id': 'android:id/alertTitle', 'text': "Vigil isn't responding"},
            {'package': 'android', 'resource-id': 'android:id/aerr_close', 'text': 'Close app', 'bounds': '[100,200][300,260]'},
        )
        self.assertFalse(_smoke_common.dismiss_system_anr(fake_adb, vigil_anr))
        self.assertEqual(taps, [])

    def test_extract_single_line_adb_grant_device_command_validates_exact_contract(self):
        expected_inner = (
            'pm grant --user 0 com.vigil.app android.permission.DUMP'
            ' && pm grant --user 0 com.vigil.app android.permission.PACKAGE_USAGE_STATS'
            ' && (cmd appops set --user 0 com.vigil.app ACCESS_RESTRICTED_SETTINGS allow || true)'
            ' && cmd appops set --user 0 com.vigil.app GET_USAGE_STATS allow'
        )
        valid_cmd = f'adb shell "{expected_inner}"'
        self.assertEqual(
            check_direct_access.extract_single_line_adb_grant_device_command(valid_cmd, user_id=0),
            expected_inner,
        )
        for bad in (
            valid_cmd + '\necho injected',
            valid_cmd.replace('--user 0', '--user 10'),
            valid_cmd.replace('com.vigil.app', 'com.other.app'),
            'adb shell "pm grant --user 0 com.vigil.app android.permission.DUMP"',
            '',
        ):
            with self.assertRaises(AssertionError):
                check_direct_access.extract_single_line_adb_grant_device_command(bad, user_id=0)

    def test_verify_in_app_single_line_adb_grant_navigates_validates_and_executes(self):
        expected_inner = (
            'pm grant --user 0 com.vigil.app android.permission.DUMP'
            ' && pm grant --user 0 com.vigil.app android.permission.PACKAGE_USAGE_STATS'
            ' && (cmd appops set --user 0 com.vigil.app ACCESS_RESTRICTED_SETTINGS allow || true)'
            ' && cmd appops set --user 0 com.vigil.app GET_USAGE_STATS allow'
        )
        valid_cmd = f'adb shell "{expected_inner}"'
        raw_shell_calls = []

        def fake_adb(*args, **kwargs):
            if args == ('shell', 'dumpsys', 'package', 'com.vigil.app'):
                return (
                    'android.permission.DUMP: granted=true\n'
                    'android.permission.PACKAGE_USAGE_STATS: granted=true\n'
                )
            if args == ('shell', 'cmd', 'appops', 'get', '--user', '0', 'com.vigil.app', 'GET_USAGE_STATS'):
                return 'Uid mode: allow'
            return ''

        ungranted_conn = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: unknown'},
            {
                'package': 'com.vigil.app',
                'resource-id': 'com.vigil.app:id/connectionSource',
                'text': _smoke_common.CONNECTION_ACCESS_HINT,
                'bounds': '[40,200][1000,320]',
            },
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/diagBtn', 'text': 'Open FCM diagnostics'},
        )
        settings_ui = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/adbGrantBtn', 'text': 'Grant via ADB on a computer', 'bounds': '[40,600][1000,720]'},
        )
        dialog_ui = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/adbGrantCommands', 'text': valid_cmd},
        )
        connected_conn = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: Connected'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/connectionSource', 'text': 'Last checked: 12/8/26, 1:19 AM'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/diagBtn', 'text': 'Open FCM diagnostics'},
        )
        node_seq = [
            ungranted_conn,  # main() -> ensure_connection_tab()
            ungranted_conn,  # verify -> ensure_connection_tab()
            settings_ui,     # find_adb_grant_btn
            dialog_ui,       # read_dialog_command
            connected_conn,  # main() -> ensure_connection_tab()
            connected_conn,  # dashboard('Connected', True)
        ]

        with mock.patch.object(check_direct_access, 'adb', side_effect=fake_adb), \
             mock.patch.object(check_direct_access, 'run_raw_device_shell', side_effect=lambda cmd: raw_shell_calls.append(cmd) or ''), \
             mock.patch.object(check_direct_access, 'nodes', side_effect=node_seq), \
             mock.patch.object(_smoke_common.time, 'sleep'):
            check_direct_access.verify_in_app_single_line_adb_grant()

        self.assertEqual(raw_shell_calls, [expected_inner])


class GradleRetryTests(unittest.TestCase):
    def test_retries_only_transient_dependency_errors(self):
        self.assertTrue(gradle_retry.is_transient_dependency_failure(
            "Could not GET 'https://repo.maven.apache.org/maven2/com/google/code/gson/gson/2.11.0/gson-2.11.0.pom'.\n"
            "Received status code 429 from server: Too Many Requests\n"
            "Could not resolve com.google.code.gson:gson:2.11.0."
        ))
        self.assertFalse(gradle_retry.is_transient_dependency_failure(
            "Could not GET 'https://repo.maven.apache.org/maven2/missing.pom'.\n"
            "Received status code 404 from server: Not Found\n"
            "Could not resolve com.example:missing:1.0."
        ))
        self.assertFalse(gradle_retry.is_transient_dependency_failure(
            "> Task :app:testDebugUnitTest FAILED\n"
            "Could not GET 'https://example.test/fixture'\n"
            "Received status code 429 from server: Too Many Requests\n"
            "Caused by: org.gradle.api.tasks.VerificationException: There were failing tests."
        ))
        self.assertFalse(gradle_retry.is_transient_dependency_failure(
            "> Task :app:compileDebugJavaWithJavac FAILED\n"
            "error: cannot find symbol\n"
            "Could not resolve something; Read timed out"
        ))

    def test_run_gradle_retries_transient_429_and_never_retries_test_failure(self):
        class FakeProc:
            def __init__(self, lines, code):
                self.stdout = iter(lines)
                self._code = code

            def wait(self):
                return self._code

        transient_procs = iter([
            FakeProc([
                "Could not resolve com.google.code.gson:gson:2.11.0.\n",
                "Received status code 429 from server: Too Many Requests\n",
            ], 1),
            FakeProc(["BUILD SUCCESSFUL\n"], 0),
        ])
        with mock.patch.object(gradle_retry.subprocess, 'Popen', side_effect=lambda *a, **kw: next(transient_procs)), \
             mock.patch.object(gradle_retry.time, 'sleep') as sleep_mock:
            self.assertEqual(gradle_retry.run_gradle([':app:assembleDebug'], max_attempts=3, retry_delay=1), 0)
            sleep_mock.assert_called_once_with(1)

        test_fail_calls = {'n': 0}

        def make_test_fail(*a, **kw):
            test_fail_calls['n'] += 1
            return FakeProc([
                "> Task :app:testDebugUnitTest FAILED\n",
                "Could not GET 'https://example.test/x' Received status code 429\n",
            ], 1)

        with mock.patch.object(gradle_retry.subprocess, 'Popen', side_effect=make_test_fail), \
             mock.patch.object(gradle_retry.time, 'sleep') as sleep_mock:
            self.assertEqual(gradle_retry.run_gradle([':app:testDebugUnitTest'], max_attempts=3, retry_delay=1), 1)
            self.assertEqual(test_fail_calls['n'], 1)
            sleep_mock.assert_not_called()


if __name__ == '__main__':
    unittest.main()
