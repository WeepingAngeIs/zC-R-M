"""Exact beta.5 identity for one native UI-to-playback continuation."""
import os
import zipfile
from battle_case_common import ROOT, require, digest, read, write, safe_relative

SOURCE = '350c83ff9ea3bbd3caf153997db3941fbf85f352'
BASE_RUN = '46940998025'
BASE_ARTIFACT = '15639338057'
JAR_NAME = 'cobblemon-reactive-music-presets-0.1.0-beta.5.jar'
JAR_SHA = '8563feffb12b99e8fd503e1c241afe7e00781777074b63eacbfdecfefdef2291'
JAR_BYTES = 951207
CHECKPOINTS = ('normal-world', 'normal-settings', 'normal-selected', 'playback-return')


def candidate():
    audit = read(ROOT / 'build/ci/archive-audit.json')
    require(isinstance(audit, list) and len(audit) == 1, 'Missing original beta.5 archive audit')
    entry = audit[0]
    jar = ROOT / 'build/libs' / JAR_NAME
    require(entry['file'] == str(jar.relative_to(ROOT)) and entry['source_commit'] == SOURCE
            and entry['sha256'] == JAR_SHA and entry['bytes'] == JAR_BYTES
            and entry['test_harness_excluded'] is True and entry['private_recordings_bundled'] is False
            and entry['crc_error'] is None and digest(jar) == JAR_SHA and jar.stat().st_size == JAR_BYTES,
            'Exact beta.5 candidate changed')
    with zipfile.ZipFile(jar) as archive:
        require(archive.testzip() is None, 'Candidate ZIP corruption')
        manifest = archive.read('META-INF/MANIFEST.MF').decode().replace('\r\n ', '').replace('\r\n', '\n')
        require('Build-Commit: ' + SOURCE in manifest, 'Wrong candidate manifest source')
    return entry
