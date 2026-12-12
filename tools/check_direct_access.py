#!/usr/bin/env python3
"""Black-box checks of one-time grants in the actual minified, non-debuggable APK."""
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET

from _smoke_common import (
    CONNECTION_ACCESS_HINT,
    dismiss_system_anr,
    dump_ui_nodes,
    has_allowed_evidence,
    has_valid_direct_source,
    run_adb,
    tap_node,
    wait_until,
)

PACKAGE = 'com.vigil.app'
COMPONENT = PACKAGE + '/.GuardTileService'
DUMP = 'android.permission.DUMP'
USAGE = 'android.permission.PACKAGE_USAGE_STATS'
lines = []
original_tiles = None
installed = False


def adb(*args, timeout=30):
    return run_adb(*args, timeout=timeout)


def run_raw_device_shell(device_command, timeout=30):
    """Execute a pre-validated remote device shell command verbatim (same argv as `adb shell "<cmd>"`)."""
    return subprocess.check_output(
        ['adb', 'shell', device_command],
        text=True,
        stderr=subprocess.STDOUT,
        timeout=timeout,
    ).strip()


def extract_single_line_adb_grant_device_command(raw_text, user_id=0):
    """Validate the displayed in-app ADB grant command and return its inner remote shell command."""
    if not isinstance(raw_text, str):
        raise AssertionError('ADB grant command text must be a string')
    text = raw_text.strip()
    if '\n' in text or '\r' in text:
        raise AssertionError(f'ADB grant command must be single-line: {text!r}')
    expected_inner = (
        f'pm grant --user {user_id} {PACKAGE} {DUMP}'
        f' && pm grant --user {user_id} {PACKAGE} {USAGE}'
        f' && (cmd appops set --user {user_id} {PACKAGE} ACCESS_RESTRICTED_SETTINGS allow || true)'
        f' && cmd appops set --user {user_id} {PACKAGE} GET_USAGE_STATS allow'
    )
    expected_full = f'adb shell "{expected_inner}"'
    if text != expected_full:
        raise AssertionError(f'Unexpected ADB grant command:\n  got:  {text!r}\n  want: {expected_full!r}')
    return expected_inner


def log(message):
    lines.append(message)
    print(message, flush=True)


def nodes(retries=3):
    return dump_ui_nodes(
        adb,
        '/data/local/tmp/fcmguard-direct-ui.xml',
        local_artifact='artifacts/direct-access-ui.xml',
        retries=retries,
        shell_prefix=True,
    )


def wait_for(probe, description, timeout=60):
    return wait_until(
        probe,
        description,
        timeout=timeout,
        interval=1,
        on_success=lambda desc: log(desc + ': OK'),
        ignore_errors=(subprocess.SubprocessError, ET.ParseError, RuntimeError),
    )


def tap(node):
    tap_node(adb, node)


def swipe_small():
    width, height = map(int, re.findall(r'(\d+)x(\d+)', adb('shell', 'wm', 'size'))[-1])
    adb('shell', 'input', 'swipe', str(width // 2), str(height * 60 // 100),
        str(width // 2), str(height * 50 // 100), '300')


def ensure_connection_tab(current=None):
    current = nodes() if current is None else current
    if any(n.get('resource-id') == PACKAGE + ':id/statusHeadline' for n in current):
        return current
    tab = next((n for n in current if n.get('resource-id') == PACKAGE + ':id/nav_connection'), None)
    if tab is not None:
        tap(tab)
        time.sleep(0.5)
        return nodes()
    return current


def main():
    adb('shell', 'cmd', 'statusbar', 'collapse')
    adb('shell', 'am', 'start', '-W', '--activity-single-top', '--activity-clear-top',
        '-n', PACKAGE + '/.MainActivity', '--ez', 'suppress_auto_update_prompt', 'true')
    ensure_connection_tab()


STABILITY_TEXT_IDS = (
    'stabilityText',
    'stabilityDropsValue',
    'stabilityDelayValue',
    'stabilityReasonText',
    'stabilityGuidanceText',
)


def _node_text(current, view_id):
    return next((n.get('text', '') for n in current if n.get('resource-id') == PACKAGE + ':id/' + view_id), '')


def _stability_cleared(current):
    if any(n.get('resource-id') == PACKAGE + ':id/stabilityCard' for n in current):
        return False
    return all(_node_text(current, view_id) == '' for view_id in STABILITY_TEXT_IDS)


def _card_snapshot(current):
    return (
        _node_text(current, 'statusHeadline'),
        _node_text(current, 'connectionSource'),
        _stability_cleared(current),
        _node_text(current, 'evidenceText'),
        any(n.get('resource-id') == PACKAGE + ':id/diagBtn' for n in current),
    )


def _status_matches(headline, source, stability_cleared, evidence, expected_headline, state, direct):
    if headline.casefold() != expected_headline or not has_allowed_evidence(evidence):
        return False
    if direct:
        return has_valid_direct_source(source, state)
    return source == CONNECTION_ACCESS_HINT and stability_cleared


def dashboard(state, direct=True, relaunch_state=None):
    current = ensure_connection_tab()
    if dismiss_system_anr(adb, current):
        main()
        return False
    if not any(n.get('package') == PACKAGE for n in current):
        now = time.monotonic()
        if relaunch_state is None or now - relaunch_state['last'] >= 5:
            if relaunch_state is not None:
                relaunch_state['last'] = now
            main()
            current = ensure_connection_tab()
    expected_headline = ('FCM connection: ' + state).casefold()
    headline, source, stability_cleared, evidence, has_diag_btn = _card_snapshot(current)
    if headline.casefold() == expected_headline and not source:
        swipe_small()
        current = nodes()
        headline, source, stability_cleared, evidence, has_diag_btn = _card_snapshot(current)
    if not _status_matches(headline, source, stability_cleared, evidence, expected_headline, state, direct):
        return False
    if has_diag_btn:
        return True
    # Short viewports with the 24-hour stability panel visible may need up to 3 small scrolls to bring
    # diagBtn into view; verify the lower portion of the card independently without requiring
    # statusHeadline to stay onscreen simultaneously, while rejecting conflicting status or leaked fields.
    for _ in range(3):
        swipe_small()
        current = nodes()
        headline2, source2, stability_cleared2, evidence2, has_diag_btn2 = _card_snapshot(current)
        if not has_allowed_evidence(evidence2):
            return False
        if headline2 and headline2.casefold() != expected_headline:
            return False
        if direct:
            if source2 and not has_valid_direct_source(source2, state):
                return False
        else:
            if source2 and source2 != CONNECTION_ACCESS_HINT:
                return False
            if not stability_cleared2:
                return False
        if has_diag_btn2:
            return True
    return False


def verify_in_app_single_line_adb_grant():
    """Open the in-app ADB grant dialog via the ungranted hero hint, validate and execute its command."""
    main()
    current = ensure_connection_tab()
    hint = next(
        (n for n in current
         if n.get('resource-id') == PACKAGE + ':id/connectionSource'
         and n.get('text', '') == CONNECTION_ACCESS_HINT),
        None,
    )
    if hint is not None:
        tap(hint)
    else:
        settings_tab = next((n for n in current if n.get('resource-id') == PACKAGE + ':id/nav_settings'), None)
        assert settings_tab is not None, 'Unable to reach Settings tab from ungranted Connection tab'
        tap(settings_tab)

    found_btn = [None]

    def find_adb_grant_btn():
        ui = nodes()
        if dismiss_system_anr(adb, ui):
            return False
        btn = next((n for n in ui if n.get('resource-id') == PACKAGE + ':id/adbGrantBtn'), None)
        if btn is not None:
            found_btn[0] = btn
            return True
        settings_tab = next((n for n in ui if n.get('resource-id') == PACKAGE + ':id/nav_settings'), None)
        if settings_tab is not None and settings_tab.get('selected') != 'true':
            tap(settings_tab)
        else:
            swipe_small()
        return False

    wait_for(find_adb_grant_btn, 'Locate in-app ADB grant button', timeout=30)
    tap(found_btn[0])

    def read_dialog_command():
        ui = nodes()
        if dismiss_system_anr(adb, ui):
            return ''
        return _node_text(ui, 'adbGrantCommands')

    displayed_command = wait_for(read_dialog_command, 'Read in-app single-line ADB command', timeout=20)
    device_cmd = extract_single_line_adb_grant_device_command(displayed_command, user_id=0)
    adb('shell', 'input', 'keyevent', '4')
    run_raw_device_shell(device_cmd)

    pkg_dump = adb('shell', 'dumpsys', 'package', PACKAGE)
    assert f'{DUMP}: granted=true' in pkg_dump, 'Single-line ADB grant did not grant DUMP'
    assert f'{USAGE}: granted=true' in pkg_dump, 'Single-line ADB grant did not grant PACKAGE_USAGE_STATS'
    appops_out = adb('shell', 'cmd', 'appops', 'get', '--user', '0', PACKAGE, 'GET_USAGE_STATS')
    assert 'allow' in appops_out.lower(), f'Single-line ADB grant did not allow GET_USAGE_STATS: {appops_out!r}'

    main()
    relaunch_state = {'last': time.monotonic()}
    wait_for(
        lambda: dashboard('Connected', True, relaunch_state),
        'In-app single-line ADB grant yields Connected',
        timeout=60,
    )


def unknown(label):
    main()
    relaunch_state = {'last': time.monotonic()}
    wait_for(lambda: dashboard('Unknown', False, relaunch_state), label)


def launch_google_diagnostics():
    for command in (('shell', 'wm', 'dismiss-keyguard'),
                    ('shell', 'cmd', 'statusbar', 'collapse'),
                    ('shell', 'am', 'start', '-W', '-n', 'com.google.android.gms/.gcm.GcmDiagnostics')):
        try:
            adb(*command)
        except subprocess.SubprocessError:
            pass


def compare(label, state, timeout=60):
    launch_google_diagnostics()
    last_gms_launch = time.monotonic()

    def google():
        nonlocal last_gms_launch
        current = nodes()
        if dismiss_system_anr(adb, current):
            last_gms_launch = time.monotonic()
            launch_google_diagnostics()
            return False
        has_gms = False
        for node in current:
            if node.get('package') != 'com.google.android.gms':
                continue
            has_gms = True
            match = re.match(r'^Server:\s*(Connected|Disconnected|Connecting|Not connected)\b', node.get('text', ''), re.I)
            if match and ('Connected' if match[1].lower() == 'connected' else 'Disconnected') == state:
                return True
        if not has_gms and time.monotonic() - last_gms_launch >= 5:
            last_gms_launch = time.monotonic()
            launch_google_diagnostics()
        return False

    wait_for(google, label + ' actual Google Diagnostics=' + state, timeout=timeout)
    main()
    relaunch_state = {'last': time.monotonic()}
    wait_for(lambda: dashboard(state, True, relaunch_state), label + ' own-app diagnostic source=' + state, timeout=timeout)
    adb('shell', 'cmd', 'statusbar', 'expand-settings')
    last_expand = time.monotonic()

    def tile():
        nonlocal last_expand
        current = nodes()
        if dismiss_system_anr(adb, current):
            last_expand = time.monotonic()
            adb('shell', 'cmd', 'statusbar', 'expand-settings')
            return False
        if not any(n.get('package') == 'com.android.systemui' for n in current):
            if time.monotonic() - last_expand >= 5:
                last_expand = time.monotonic()
                adb('shell', 'cmd', 'statusbar', 'expand-settings')
            return False
        # Android 17's compact tile exposes its content description instead of its label.
        # Do not collapse/re-expand once SystemUI is visible, so live tile refresh regressions stay caught.
        return any(n.get('package') == 'com.android.systemui' and
                   (('FCM · ' + state) in (n.get('text', '') + ' ' + n.get('content-desc', '')) or
                    n.get('content-desc') == 'FCM connection: ' + state) for n in current)

    wait_for(tile, label + ' actual SystemUI tile=' + state, timeout=timeout)
    adb('shell', 'cmd', 'statusbar', 'collapse')


def run():
    global original_tiles, installed
    assert adb('shell', 'getprop', 'ro.kernel.qemu') == '1', 'Disposable emulator required'
    assert adb('shell', 'getprop', 'ro.build.version.sdk') == '37', 'Android 17 only'
    Path('artifacts/screenshots').mkdir(parents=True, exist_ok=True)
    try:
        assert 'package:moe.shizuku.privileged.api' not in adb('shell', 'pm', 'list', 'packages', 'moe.shizuku.privileged.api'), 'Shizuku must be absent'
        adb('install', '-r', 'artifacts/FCMGuard-release-testing-only.apk')
        installed = True
        package_dump = adb('shell', 'dumpsys', 'package', PACKAGE)
        flags = re.search(r'\bflags=\[([^\]]+)\]', package_dump)
        assert flags and 'DEBUGGABLE' not in flags[1], 'Must test the non-debuggable minified release'
        before = adb('shell', 'settings', 'get', 'system', 'MILLET_NO_RESTRICT_APP')
        original_tiles = adb('shell', 'settings', 'get', 'secure', 'sysui_qs_tiles')
        adb('shell', 'cmd', 'statusbar', 'add-tile', COMPONENT)
        spec = 'custom(' + COMPONENT + ')'
        tail = 'internet,bt' if original_tiles in ('null', 'default', '') else original_tiles
        tail = ','.join(item for item in tail.split(',') if item != spec)
        adb('shell', 'settings', 'put', 'secure', 'sysui_qs_tiles', spec + ',' + tail)
        unknown('No grants cannot claim Connected')
        verify_in_app_single_line_adb_grant()
        adb('shell', 'pm', 'revoke', '--user', '0', PACKAGE, DUMP)
        adb('shell', 'pm', 'revoke', '--user', '0', PACKAGE, USAGE)
        adb('shell', 'cmd', 'appops', 'set', '--user', '0', PACKAGE, 'GET_USAGE_STATS', 'default')
        unknown('Revoked after in-app single-line ADB grant')
        adb('shell', 'pm', 'grant', '--user', '0', PACKAGE, DUMP)
        unknown('DUMP alone cannot claim Connected')
        adb('shell', 'pm', 'grant', '--user', '0', PACKAGE, USAGE)
        adb('shell', 'cmd', 'appops', 'set', '--user', '0', PACKAGE, 'GET_USAGE_STATS', 'ignore')
        unknown('Denied usage AppOp cannot claim Connected')
        adb('shell', 'cmd', 'appops', 'set', '--user', '0', PACKAGE, 'GET_USAGE_STATS', 'allow')
        compare('Granted; Shizuku absent', 'Connected')
        adb('shell', 'settings', 'put', 'global', 'adb_wifi_enabled', '0')
        compare('Wireless debugging disabled', 'Connected')
        adb('shell', 'cmd', 'connectivity', 'airplane-mode', 'enable')
        compare('Offline', 'Disconnected')
        adb('shell', 'cmd', 'connectivity', 'airplane-mode', 'disable')
        compare('Network restored', 'Connected')
        adb('shell', 'pm', 'revoke', '--user', '0', PACKAGE, DUMP)
        unknown('DUMP revoked clears old evidence')
        adb('shell', 'pm', 'grant', '--user', '0', PACKAGE, DUMP)
        adb('shell', 'pm', 'revoke', '--user', '0', PACKAGE, USAGE)
        unknown('Usage permission revoked clears old evidence')
        adb('shell', 'pm', 'grant', '--user', '0', PACKAGE, USAGE)
        adb('shell', 'cmd', 'appops', 'set', '--user', '0', PACKAGE, 'GET_USAGE_STATS', 'allow')
        compare('Permissions restored', 'Connected')
        adb('shell', 'cmd', 'appops', 'set', '--user', '0', PACKAGE, 'GET_USAGE_STATS', 'ignore')
        unknown('Usage AppOp revoked clears old evidence')
        adb('shell', 'cmd', 'appops', 'set', '--user', '0', PACKAGE, 'GET_USAGE_STATS', 'default')
        compare('Default usage AppOp with both permissions', 'Connected')
        adb('reboot')
        subprocess.run(['adb', 'wait-for-device'], check=True, timeout=120)

        def unlocked():
            return (adb('shell', 'getprop', 'sys.boot_completed') == '1' and
                    'RUNNING_UNLOCKED' in adb('shell', 'am', 'get-started-user-state', '0'))

        wait_for(unlocked, 'Reboot completes with unlocked user', 120)
        try:
            adb('shell', 'wm', 'dismiss-keyguard')
        except subprocess.SubprocessError:
            pass
        adb('shell', 'input', 'keyevent', '82')
        compare('Grants survive reboot; Shizuku absent', 'Connected', timeout=120)
        assert before == adb('shell', 'settings', 'get', 'system', 'MILLET_NO_RESTRICT_APP'), 'System list changed'
        notifications = adb('shell', 'dumpsys', 'notification')
        assert not re.search(r'NotificationRecord[^\n]*pkg=com\.vigil\.app\b', notifications)
        services = adb('shell', 'dumpsys', 'activity', 'services', PACKAGE)
        assert 'isForeground=true' not in services, 'Unexpected foreground service'
        Path('artifacts/screenshots/07-release-direct-access.png').write_bytes(subprocess.check_output(['adb', 'exec-out', 'screencap', '-p'], timeout=15))
        log('DIRECT_ACCESS_RELEASE_OK: own app identity, minified non-debuggable release, real Google/tile agreement, offline/restored, grant revocations and reboot; no Shizuku or persistent notification')
    finally:
        Path('artifacts').mkdir(parents=True, exist_ok=True)
        Path('artifacts/direct-access-smoke.log').write_text('\n'.join(lines) + '\n')
        for command in [('shell', 'cmd', 'connectivity', 'airplane-mode', 'disable'),
                        ('shell', 'cmd', 'statusbar', 'collapse'),
                        ('shell', 'cmd', 'statusbar', 'remove-tile', COMPONENT)]:
            try:
                adb(*command)
            except subprocess.SubprocessError:
                pass
        if installed:
            try:
                adb('uninstall', PACKAGE)
            except subprocess.SubprocessError:
                pass
        if original_tiles is not None:
            try:
                if original_tiles == 'null':
                    adb('shell', 'settings', 'delete', 'secure', 'sysui_qs_tiles')
                else:
                    adb('shell', 'settings', 'put', 'secure', 'sysui_qs_tiles', original_tiles)
            except subprocess.SubprocessError:
                pass


if __name__ == '__main__':
    run()
