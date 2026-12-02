"""Bind the fresh hosted beta.4 audit to the packaged runtime checks."""
import os
from battle_case_common import ROOT, read, write, digest, require

require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('CRMP_HANDOFF_FIX') == 'true', 'Hosted candidate only')
audit = read(ROOT / 'build/ci/archive-audit.json')
require(isinstance(audit, list) and len(audit) == 1, 'Expected exactly one newly audited candidate')
record = audit[0]
jar = ROOT / 'build/libs/cobblemon-reactive-music-presets-0.1.0-beta.4.jar'
require(record['file'] == str(jar.relative_to(ROOT)) and record['source_commit'] == os.environ['GITHUB_SHA']
        and record['sha256'] == digest(jar) and record['bytes'] == jar.stat().st_size
        and record['test_harness_excluded'] is True and record['private_recordings_bundled'] is False
        and record['crc_error'] is None, 'Candidate identity or archive scope differs')
write(ROOT / 'build/ci/handoff-candidate.json', dict(record, runtime_verification='pending native dimension case'))
