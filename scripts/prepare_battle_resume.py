"""Retain the exact beta.2 JAR and completed evidence for a hosted battle-only check."""
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import shutil
import struct
import subprocess
import xml.etree.ElementTree as ET
import zipfile

if os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('CRMP_BATTLE_ONLY') != 'true':
    raise SystemExit('Battle evidence reuse is restricted to the explicit free hosted workflow path.')

SOURCE = 'fb86ebd759ea110932e7a0641b84aa5d00a14d11'
HARNESS = 'f51c9213d04cf1bfc04ed9a03602c4127db3681c'
RUN = '46736208923'
ATTEMPT = '1'
ARTIFACT = '15535283061'
ARTIFACT_NAME = 'crmp-evidence-46736208923-1'
JAR_NAME = 'cobblemon-reactive-music-presets-0.1.0-beta.2.jar'
JAR_SHA256 = 'ff450e9f8a81cb6d1fb080cf37f179e2d3b4b193ce4ff6efe0888cde248b2c04'
JAR_BYTES = 950141
PROTECTED = ['src/main', 'gradle.properties', 'settings.gradle', 'scripts/generate_audio.py']
ROOT = Path.cwd()
INPUT = ROOT / 'build/reuse/beta2'
OUT = ROOT / 'build/ci'
PRESERVED = OUT / ('reused-beta2-' + RUN)
JAR = ROOT / 'build/libs' / JAR_NAME
ORIGIN = INPUT / 'build/ci'
ORIGINAL_RUNS = {'46733410383': SOURCE, RUN: HARNESS}


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def safe_relative(value):
    require(isinstance(value, str) and value and '\\' not in value, 'Invalid prior evidence path')
    path = PurePosixPath(value)
    require(not path.is_absolute() and '..' not in path.parts and '.' not in path.parts,
            'Unsafe prior evidence path: ' + value)
    return Path(*path.parts)


def digest(path):
    require(path.is_file() and not path.is_symlink(), 'Missing or linked evidence file: ' + str(path.relative_to(ROOT)))
    return hashlib.sha256(path.read_bytes()).hexdigest()


def read_json(path):
    digest(path)
    return json.loads(path.read_text(encoding='utf-8'))


subprocess.run(['git', 'cat-file', '-e', SOURCE + '^{commit}'], check=True)
changed = subprocess.run(['git', 'diff', '--name-only', SOURCE, 'HEAD', '--', *PROTECTED],
                         check=True, text=True, stdout=subprocess.PIPE).stdout.strip()
require(not changed, 'The exact beta.2 product cannot be reused after protected inputs changed: ' + changed)
original_jar = INPUT / 'build/libs' / JAR_NAME
require(original_jar.stat().st_size == JAR_BYTES and digest(original_jar) == JAR_SHA256,
        'Downloaded beta.2 JAR does not match the pinned tested bytes')
with zipfile.ZipFile(original_jar) as archive:
    manifest = archive.read('META-INF/MANIFEST.MF').decode('utf-8').replace('\r\n', '\n').replace('\n ', '')
    attributes = dict(line.split(': ', 1) for line in manifest.splitlines() if ': ' in line)
    require(attributes.get('Build-Commit') == SOURCE, 'Pinned beta.2 JAR has different source provenance')
    require(not any(name.startswith(('dev/anya/crmp/dev/', 'dev/anya/crmp/probe/')) for name in archive.namelist()),
            'The production deliverable includes a test driver')

prior = read_json(ORIGIN / 'evidence-index.json')
require(prior.get('source_commit') == SOURCE and prior.get('harness_commit') == HARNESS,
        'The prior green evidence identifies a different product or harness commit')
require(str(prior.get('run_id')) == RUN and str(prior.get('run_attempt')) == ATTEMPT,
        'The downloaded evidence is not from the pinned green run')
require(prior.get('runtime_success') is True and prior.get('screenshots_complete') is True
        and prior.get('problems') == [], 'The prior evidence is incomplete or contains failures')
audit = read_json(ORIGIN / 'archive-audit.json')
require(isinstance(audit, list) and len(audit) == 1, 'Expected one prior JAR audit')
require(audit[0].get('sha256') == JAR_SHA256 and audit[0].get('bytes') == JAR_BYTES
        and audit[0].get('source_commit', audit[0].get('commit')) == SOURCE,
        'The preserved audit differs from the exact production JAR')

captures = prior.get('captures', [])
require(len(captures) == 26 and all(item.get('status') == 'captured' for item in captures),
        'The pinned green artifact must contain its 26 original captures')
relocated_captures = []
for entry in captures:
    screenshot = entry.get('screenshot', {})
    screenshot_path = safe_relative(screenshot.get('path'))
    result_path = safe_relative(entry.get('result'))
    require(screenshot_path.parts[:2] == ('build', 'ci') and result_path.parts[:2] == ('build', 'ci'),
            'A prior capture points outside its evidence directory')
    path = INPUT / screenshot_path
    require(screenshot.get('sha256') == digest(path), 'A prior original capture changed: ' + str(screenshot_path))
    raw = path.read_bytes()
    require(len(raw) >= 24 and raw[:8] == b'\x89PNG\r\n\x1a\n' and raw[12:16] == b'IHDR',
            'A prior capture is not a PNG: ' + str(screenshot_path))
    require(list(struct.unpack('>II', raw[16:24])) == [screenshot.get('width'), screenshot.get('height')],
            'Prior PNG dimensions differ from their original record')
    record = read_json(INPUT / result_path)
    capture_run = str(record.get('runId'))
    require(capture_run in ORIGINAL_RUNS and record.get('sourceCommit') == SOURCE
            and str(record.get('runAttempt')) == '1', 'Prior capture provenance differs: ' + str(result_path))
    require(record.get('harnessCommit', record.get('sourceCommit')) == ORIGINAL_RUNS[capture_run],
            'Prior capture harness provenance differs: ' + str(result_path))
    require(record.get('screenshot') == screenshot, 'Prior screenshot index disagrees with its original checkpoint')
    require(str(entry.get('run_id')) == capture_run and entry.get('source_commit') == SOURCE,
            'Prior capture index changed its source/run identity')
    if capture_run == RUN:
        packaged = record.get('packagedRuntime', {})
        require(packaged.get('jarSha256') == JAR_SHA256 and packaged.get('productCommit') == SOURCE,
                'Prior packaged-client capture identifies a different JAR')
    relocated_captures.append({
        'checkpoint': entry['checkpoint'], 'status': 'captured',
        'original_result': str(result_path),
        'result': str((PRESERVED / result_path).relative_to(ROOT)),
        'original_screenshot_path': str(screenshot_path),
        'screenshot_path': str((PRESERVED / screenshot_path).relative_to(ROOT)),
        'screenshot': screenshot,
        'source_commit': SOURCE, 'harness_commit': ORIGINAL_RUNS[capture_run],
        'run_id': capture_run, 'run_attempt': '1',
        'run_url': f'https://github.com/WeepingAngeIs/zC-R-M/actions/runs/{capture_run}',
        'runtime_source': entry.get('runtime_source'),
        'packaged_jar_sha256': entry.get('packaged_jar_sha256'),
        'reused_from_prior_run': True,
    })

tests = failures = errors = skipped = 0
xmls = sorted((INPUT / 'build/test-results/test').glob('TEST-*.xml'))
require(bool(xmls), 'The completed unit-test XML results are missing')
for path in xmls:
    digest(path)
    suite = ET.parse(path).getroot()
    tests += int(suite.get('tests', '0'))
    failures += int(suite.get('failures', '0'))
    errors += int(suite.get('errors', '0'))
    skipped += int(suite.get('skipped', '0'))
require(tests == 78 and failures == errors == skipped == 0, 'The pinned 78-test baseline is not a complete pass')
require(read_json(ORIGIN / 'hosted-smoke-summary.json').get('success') is True,
        'The preserved dedicated-server/client regression is not successful')
require(read_json(ORIGIN / 'playlist/playlist-smoke-summary.json').get('success') is True,
        'The preserved six-case packaged playlist check is not successful')

require(not PRESERVED.exists(), 'Refusing to overwrite a prior reuse directory')
JAR.parent.mkdir(parents=True, exist_ok=True)
require(not list(JAR.parent.glob('*.jar')), 'Refusing to replace an existing deliverable JAR')
OUT.mkdir(parents=True, exist_ok=True)
shutil.copyfile(original_jar, JAR)
require(digest(JAR) == JAR_SHA256, 'Copied production JAR differs from the pinned original')

preserved_files = []
roots = [INPUT / 'build/ci', INPUT / 'build/reports', INPUT / 'build/test-results']
files = {path for directory in roots if directory.is_dir() for path in directory.rglob('*') if path.is_file()}
files.update((INPUT / 'run').glob('ci-*/logs/latest.log'))
for source_path in sorted(files):
    relative = source_path.relative_to(INPUT)
    source_hash = digest(source_path)
    require(source_path.suffix.lower() not in {'.mp3', '.ogg', '.wav', '.zip', '.jar', '.exe', '.dll', '.so'},
            'Unexpected binary soundtrack or executable in prior evidence: ' + str(relative))
    target = PRESERVED / relative
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(source_path, target)
    require(digest(target) == source_hash, 'Relocated prior evidence changed: ' + str(relative))
    preserved_files.append({'original_path': str(relative), 'path': str(target.relative_to(ROOT)),
                            'sha256': source_hash, 'bytes': source_path.stat().st_size})

record = {
    'success': True, 'source_commit': SOURCE, 'harness_commit': HARNESS,
    'run_id': RUN, 'run_attempt': ATTEMPT,
    'run_url': f'https://github.com/WeepingAngeIs/zC-R-M/actions/runs/{RUN}',
    'artifact_id': ARTIFACT, 'artifact_name': ARTIFACT_NAME,
    'jar_file': str(JAR.relative_to(ROOT)), 'jar_sha256': JAR_SHA256, 'jar_bytes': JAR_BYTES,
    'protected_inputs': PROTECTED, 'protected_inputs_unchanged': True,
    'unit_tests_passed': tests, 'original_captures_preserved': len(captures),
    'preserved_directory': str(PRESERVED.relative_to(ROOT)),
    'preserved_files': preserved_files, 'captures': relocated_captures,
    'resumed_by_harness_commit': os.environ['GITHUB_SHA'],
    'resumed_in_run': os.environ['GITHUB_RUN_ID'],
    'scope': 'Exact beta.2 JAR and completed green evidence retained byte-for-byte. Only the missing real Cobblemon battle integration runs now. Old checkpoint JSON and PNGs are unchanged; relocation paths are recorded here.',
}
(OUT / 'reused-beta2.json').write_text(json.dumps(record, indent=2) + '\n')
(OUT / (JAR_NAME + '.sha256')).write_text(JAR_SHA256 + '  ' + JAR_NAME + '\n')
print(f'Reusing beta.2 {JAR_SHA256}, 78 passing tests and 26 original captures from green run {RUN}.')
