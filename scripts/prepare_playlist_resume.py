"""Reuse a pinned successful build/regression without rerunning completed jobs."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import xml.etree.ElementTree as ET
import zipfile

if os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('CRMP_RESUME_PLAYLIST') != 'true':
    raise SystemExit('Pinned playlist resume is available only in its explicit hosted workflow path.')

SOURCE = 'fb86ebd759ea110932e7a0641b84aa5d00a14d11'
RUN = '46733410383'
ATTEMPT = '1'
ARTIFACT = '15534182233'
ARTIFACT_NAME = 'crmp-evidence-46733410383-1'
JAR = Path('build/libs/cobblemon-reactive-music-presets-0.1.0-beta.2.jar')
JAR_SHA256 = 'ff450e9f8a81cb6d1fb080cf37f179e2d3b4b193ce4ff6efe0888cde248b2c04'
JAR_BYTES = 950141
PROTECTED = ['src/main', 'src/test', 'build.gradle', 'gradle.properties', 'settings.gradle', 'scripts/generate_audio.py']
CAPTURES = ['online-menu', 'online-ready', 'online-applied', 'online-reload',
            'invalid-kept', 'online-rollback', 'cached-audio', 'cached-rules',
            'failed-audio-kept', 'explicit-silence', 'late-menu', 'late-joined']
OUT = Path('build/ci')


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def digest(path):
    require(path.is_file() and not path.is_symlink(), 'Missing or linked reused evidence: ' + str(path))
    return hashlib.sha256(path.read_bytes()).hexdigest()


subprocess.run(['git', 'cat-file', '-e', SOURCE + '^{commit}'], check=True)
changed = subprocess.run(['git', 'diff', '--name-only', SOURCE, '--', *PROTECTED],
                         check=True, text=True, stdout=subprocess.PIPE).stdout.strip()
require(not changed, 'Cannot reuse results after protected product/build/test inputs changed: ' + changed)
require(JAR.stat().st_size == JAR_BYTES and digest(JAR) == JAR_SHA256, 'Pinned original JAR bytes changed')
require(sorted(Path('build/libs').glob('*.jar')) == [JAR], 'Unexpected additional deliverable JAR')
with zipfile.ZipFile(JAR) as archive:
    manifest = archive.read('META-INF/MANIFEST.MF').decode('utf-8').replace('\r\n', '\n')
    manifest = manifest.replace('\n ', '')
    attributes = dict(line.split(': ', 1) for line in manifest.splitlines() if ': ' in line)
    require(attributes.get('Build-Commit') == SOURCE, 'Pinned JAR manifest source commit differs')

audit = json.loads((OUT / 'archive-audit.json').read_text())
require(isinstance(audit, list) and len(audit) == 1, 'Expected one completed baseline JAR audit')
require(audit[0].get('sha256') == JAR_SHA256 and audit[0].get('bytes') == JAR_BYTES,
        'Baseline archive audit differs from pinned JAR')
require(audit[0].get('commit') == SOURCE and str(audit[0].get('run_id')) == RUN,
        'Baseline archive audit belongs to a different source/run')
require(json.loads((OUT / 'hosted-smoke-summary.json').read_text()).get('success') is True,
        'Baseline dedicated/server regression did not finish successfully')
for name in CAPTURES:
    result = json.loads((OUT / (name + '.json')).read_text())
    require(result.get('sourceCommit') == SOURCE and str(result.get('runId')) == RUN
            and str(result.get('runAttempt')) == ATTEMPT, 'Baseline capture provenance differs: ' + name)
    screenshot = result.get('screenshot', {})
    path = Path('build/ci/screenshots') / (name + '.png')
    require(screenshot.get('path') == str(path) and screenshot.get('sha256') == digest(path),
            'Baseline original capture changed: ' + name)

tests = failures = errors = skipped = 0
xmls = sorted(Path('build/test-results/test').glob('TEST-*.xml'))
require(bool(xmls), 'Completed baseline unit results are missing')
for path in xmls:
    suite = ET.parse(path).getroot()
    tests += int(suite.get('tests', '0'))
    failures += int(suite.get('failures', '0'))
    errors += int(suite.get('errors', '0'))
    skipped += int(suite.get('skipped', '0'))
require(tests == 78 and failures == errors == skipped == 0, 'Pinned 78-test baseline differs or did not pass')
pcm = json.loads((OUT / 'pcm-ownership.json').read_text())
require(pcm.get('source_commit') == SOURCE and str(pcm.get('run_id')) == RUN,
        'PCM implementation evidence belongs to a different source/run')

# Preserve the original audit/index as well as all successful phase results.
# Only the incomplete playlist directory is discarded before a fresh cold case.
preserved = OUT / 'reused-baseline'
preserved.mkdir(parents=True, exist_ok=True)
for name in ('archive-audit.json', 'evidence-index.json', 'EVIDENCE.md'):
    shutil.copyfile(OUT / name, preserved / name)
# Gradle may rewrite its general diagnostic report while compiling the probe.
# Keep that original separately; the actual unit HTML/XML remains in place.
gradle_problems = Path('build/reports/problems')
if gradle_problems.is_dir():
    shutil.copytree(gradle_problems, preserved / 'gradle-problems', dirs_exist_ok=True)
stale_playlist = OUT / 'playlist'
if stale_playlist.exists():
    require(not stale_playlist.is_symlink(), 'Refusing linked stale playlist evidence')
    shutil.rmtree(stale_playlist)

mutable = {OUT / name for name in ('archive-audit.json', 'evidence-index.json', 'EVIDENCE.md', 'reused-baseline.json')}
paths = {JAR}
for directory in (Path('build/reports'), Path('build/test-results'), OUT):
    paths.update(path for path in directory.rglob('*') if path.is_file() and path not in mutable
                 and not path.is_relative_to(gradle_problems))
paths.update(Path('run').glob('ci-*/logs/latest.log'))
files = [{'path': str(path), 'sha256': digest(path), 'bytes': path.stat().st_size} for path in sorted(paths)]
record = {
    'success': True, 'source_commit': SOURCE, 'run_id': RUN, 'run_attempt': ATTEMPT,
    'run_url': f'https://github.com/WeepingAngeIs/zC-R-M/actions/runs/{RUN}',
    'artifact_id': ARTIFACT, 'artifact_name': ARTIFACT_NAME,
    'jar_file': str(JAR), 'jar_sha256': JAR_SHA256, 'jar_bytes': JAR_BYTES,
    'protected_inputs': PROTECTED, 'protected_inputs_unchanged': True,
    'unit_tests_passed': tests, 'regression_captures_preserved': len(CAPTURES),
    'resumed_by_harness_commit': os.environ['GITHUB_SHA'],
    'resumed_in_run': os.environ['GITHUB_RUN_ID'],
    'preserved_files': files,
    'scope': 'Original JAR, completed unit/regression/PCM results and 12 captures reused byte-for-byte. Only the incomplete playlist is rerun.',
}
(OUT / 'reused-baseline.json').write_text(json.dumps(record, indent=2) + '\n')
print(f'Reusing exact JAR {JAR_SHA256}, 78 passing tests and 12 original captures from run {RUN}.')
