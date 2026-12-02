"""Pinned source/evidence identities for the scoped in-world UI check."""
import os
from battle_case_common import ROOT, require, digest, read, write, safe_relative

BASE_SOURCE = 'd1c0351f7496a89d3f86e2fc052beda6ad8f7bd0'
BASE_RUN = '46934607152'
BASE_ARTIFACT = '15636592562'
BASE_JAR = 'cobblemon-reactive-music-presets-0.1.0-beta.4.jar'
BASE_SHA = 'daed8454569b8c1ddb3c43d433ff7e7a712ca6e37315e43d68377b3d651496ee'
BASE_BYTES = 950367
SOURCE = os.environ.get('GITHUB_SHA', '')
JAR_NAME = 'cobblemon-reactive-music-presets-0.1.0-beta.5.jar'
CHECKPOINTS = tuple(size + '-' + scene for size in ('normal', 'compact')
                    for scene in ('world', 'settings', 'selected', 'tooltip'))


def candidate():
    audit = read(ROOT / 'build/ci/archive-audit.json')
    require(isinstance(audit, list) and len(audit) == 1, 'Expected one audited UI candidate')
    entry = audit[0]
    path = ROOT / 'build/libs' / JAR_NAME
    require(entry['file'] == str(path.relative_to(ROOT)) and entry['source_commit'] == SOURCE
            and entry['test_harness_excluded'] is True and entry['private_recordings_bundled'] is False
            and entry['crc_error'] is None and path.stat().st_size == entry['bytes']
            and digest(path) == entry['sha256'], 'Wrong exact UI candidate or archive audit')
    return entry
