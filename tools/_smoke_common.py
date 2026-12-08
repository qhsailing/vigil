"""Shared helpers for disposable-emulator UI smoke tests."""
from pathlib import Path
import re
import shlex
import subprocess
import time
import xml.etree.ElementTree as ET

CONNECTION_ACCESS_HINT = 'Grant diagnostic access in Settings for automatic checks.'
CONNECTION_CHECKED_PREFIX = 'Last checked: '
CONNECTION_UPTIME_PREFIX = 'Session uptime: '
OBSERVER_LIMITED_HINT = 'Auto-refresh is limited. Tap Refresh in the top bar.'
_CHECKED_NUMERIC_DATE_RE = re.compile(
    r'^(?P<a>\d{1,4})[/.-](?P<b>\d{1,2})[/.-](?P<c>\d{1,4})'
    r',?[\s\u00a0\u202f]+(?P<hour>\d{1,2}):(?P<minute>\d{2})(?::(?P<second>\d{2}))?'
    r'(?:[\s\u00a0\u202f]*(?P<ampm>a\.?m\.?|p\.?m\.?))?$',
    re.IGNORECASE,
)
_CHECKED_NAMED_DATE_RE = re.compile(
    r'^(?P<month>jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|'
    r'jul(?:y)?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)'
    r'\.?[\s\u00a0\u202f]+(?P<day>\d{1,2}),[\s\u00a0\u202f]+(?P<year>\d{2,4})'
    r',?[\s\u00a0\u202f]+(?P<hour>\d{1,2}):(?P<minute>\d{2})(?::(?P<second>\d{2}))?'
    r'(?:[\s\u00a0\u202f]*(?P<ampm>a\.?m\.?|p\.?m\.?))?$',
    re.IGNORECASE,
)
_UPTIME_VALUE_RE = re.compile(r'^(?:(?P<hours>\d{1,5}):(?P<mins>[0-5]\d):(?P<secs>[0-5]\d)|(?P<mm>\d{1,5}):(?P<ss>[0-5]\d))$')


def _is_valid_clock(hour, minute, second, ampm):
    if minute > 59 or (second is not None and second > 59):
        return False
    if ampm:
        return 1 <= hour <= 12
    return 0 <= hour <= 23


def _is_valid_checked_timestamp(timestamp):
    match = _CHECKED_NUMERIC_DATE_RE.match(timestamp)
    if match:
        a, b, c = int(match.group('a')), int(match.group('b')), int(match.group('c'))
        if len(match.group('a')) == 4:
            year_ok = a >= 2000
            month_day_ok = 1 <= b <= 12 and 1 <= c <= 31
        else:
            year_ok = (c >= 2000) if len(match.group('c')) == 4 else (0 <= c <= 99 and (a > 0 or b > 0))
            month_day_ok = (1 <= a <= 12 and 1 <= b <= 31) or (1 <= a <= 31 and 1 <= b <= 12)
        if not (year_ok and month_day_ok):
            return False
    else:
        match = _CHECKED_NAMED_DATE_RE.match(timestamp)
        if not match:
            return False
        day = int(match.group('day'))
        year_str = match.group('year')
        year = int(year_str)
        if not (1 <= day <= 31 and (year >= 2000 if len(year_str) == 4 else 0 <= year <= 99)):
            return False
    hour = int(match.group('hour'))
    minute = int(match.group('minute'))
    second = int(match.group('second')) if match.group('second') is not None else None
    return _is_valid_clock(hour, minute, second, match.group('ampm'))


def has_valid_direct_source(source, state):
    """Verify connectionSource shows a valid own-app check time (plus optional uptime when connected)."""
    source_lines = source.splitlines()
    if not source_lines or CONNECTION_ACCESS_HINT in source:
        return False
    first = source_lines[0]
    if not first.startswith(CONNECTION_CHECKED_PREFIX) or CONNECTION_UPTIME_PREFIX in first:
        return False
    timestamp = first[len(CONNECTION_CHECKED_PREFIX):].strip()
    if not _is_valid_checked_timestamp(timestamp):
        return False
    if len(source_lines) == 1:
        return True
    if state.casefold() != 'connected' or len(source_lines) != 2:
        return False
    second = source_lines[1]
    if not second.startswith(CONNECTION_UPTIME_PREFIX):
        return False
    return bool(_UPTIME_VALUE_RE.match(second[len(CONNECTION_UPTIME_PREFIX):].strip()))


def has_allowed_evidence(evidence):
    """Normal ready/ungranted states leave evidenceText empty (or only the observer-limited hint)."""
    return evidence in ('', OBSERVER_LIMITED_HINT)


def run_adb(*args, timeout=25, shell_only=False):
    """Run an adb command, safely shell-quoting remote shell arguments."""
    if shell_only:
        cmd = ['adb', 'shell', shlex.join(args)]
    else:
        if args and args[0] == 'shell' and len(args) > 1:
            args = ('shell', shlex.join(args[1:]))
        cmd = ['adb', *args]
    return subprocess.check_output(
        cmd,
        text=True,
        stderr=subprocess.STDOUT,
        timeout=timeout,
    ).strip()


def tap_node(adb_fn, node):
    """Tap the center of a parsed uiautomator XML node."""
    bounds = list(map(int, re.findall(r'\d+', node.get('bounds', ''))))
    assert len(bounds) == 4 and bounds[2] > bounds[0] and bounds[3] > bounds[1], node.attrib
    adb_fn('shell', 'input', 'tap', str((bounds[0] + bounds[2]) // 2), str((bounds[1] + bounds[3]) // 2))


def dismiss_system_anr(adb_fn, nodes, protected_labels=('vigil',)):
    """Dismiss unrelated Android emulator ANR dialogs (such as Pixel Launcher after reboot)."""
    close_node = next(
        (n for n in nodes if n.get('package') == 'android' and n.get('resource-id') == 'android:id/aerr_close'),
        None,
    )
    if close_node is None:
        return False
    title_node = next(
        (n for n in nodes if n.get('package') == 'android' and n.get('resource-id') == 'android:id/alertTitle'),
        None,
    )
    title_text = (title_node.get('text', '') if title_node is not None else '').casefold()
    if any(label.casefold() in title_text for label in protected_labels):
        return False
    tap_node(adb_fn, close_node)
    return True


def wait_until(probe, description, timeout=30, interval=1, on_success=None, ignore_errors=()):
    """Poll probe until truthy or timeout expires."""
    deadline = time.monotonic() + timeout
    last_error = None
    while time.monotonic() < deadline:
        try:
            value = probe()
            if value:
                if on_success is not None:
                    on_success(description)
                return value
            last_error = None
        except ignore_errors as error:
            last_error = error
        time.sleep(interval)
    if last_error is not None:
        raise AssertionError(f'{description} timed out (last error: {last_error})')
    raise AssertionError(description + ' timed out')


def dump_ui_nodes(adb_fn, remote_path, local_artifact=None, retries=3, shell_prefix=True):
    """Dump and parse a fresh Android UI hierarchy XML, rejecting stale or error dumps."""
    last_error = None
    for attempt in range(retries):
        try:
            if shell_prefix:
                adb_fn('shell', 'rm', '-f', remote_path)
                dump_out = adb_fn('shell', 'uiautomator', 'dump', remote_path)
                xml_text = adb_fn('shell', 'cat', remote_path)
            else:
                adb_fn('rm', '-f', remote_path)
                dump_out = adb_fn('uiautomator', 'dump', remote_path)
                xml_text = adb_fn('cat', remote_path)
            if 'ERROR:' in dump_out or 'dumped to:' not in dump_out:
                raise RuntimeError(f'uiautomator dump failed: {dump_out!r}')
            if not xml_text.strip():
                raise RuntimeError('uiautomator dump produced empty XML')
            nodes = list(ET.fromstring(xml_text).iter('node'))
            if local_artifact is not None:
                artifact_path = Path(local_artifact)
                artifact_path.parent.mkdir(parents=True, exist_ok=True)
                artifact_path.write_text(xml_text)
            return nodes
        except (subprocess.SubprocessError, ET.ParseError, RuntimeError) as error:
            last_error = error
            if attempt + 1 < retries:
                time.sleep(1)
    raise last_error
