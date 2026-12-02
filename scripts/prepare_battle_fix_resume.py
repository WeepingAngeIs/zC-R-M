"""Resume only the incomplete runtime with the unchanged audited beta.3 JAR."""
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import shutil
import subprocess
import xml.etree.ElementTree as ET
import zipfile

if os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('CRMP_BATTLE_FIX_RESUME') != 'true':
    raise SystemExit('Candidate reuse is restricted to the authorized free hosted continuation.')

ROOT = Path.cwd()
INPUT = ROOT / 'build/reuse/beta3'
OUT = ROOT / 'build/ci'
RUN = '46833256843'
SOURCE = '60128be9aeade136d8dbe5ab55cb435e77d27312'
JAR_NAME = 'cobblemon-reactive-music-presets-0.1.0-beta.3.jar'
JAR_SHA = 'a35dbe21cc479a8783d5bffcbc52b24e850c4623d5948df02dbac782d8905e80'
PRESERVED = OUT / ('reused-attempt-' + RUN)


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def safe_relative(value):
    require(isinstance(value, str) and value and '\\' not in value, 'Invalid retained path')
    path = PurePosixPath(value)
    require(not path.is_absolute() and '..' not in path.parts, 'Unsafe retained path')
    return Path(*path.parts)


def digest(path):
    require(path.is_file() and not path.is_symlink(), 'Missing or linked evidence: ' + str(path))
    return hashlib.sha256(path.read_bytes()).hexdigest()


def read(path):
    digest(path)
    return json.loads(path.read_text())


changed = subprocess.run(['git', 'diff', '--name-only', SOURCE, 'HEAD', '--',
    'src/main', 'src/test', 'gradle.properties', 'build.gradle', 'settings.gradle', 'scripts/generate_audio.py'],
    check=True, text=True, stdout=subprocess.PIPE).stdout.splitlines()
require(not changed, 'Candidate production/build/test inputs changed; reuse is invalid: ' + str(changed))
prior = read(INPUT / 'build/ci/evidence-index.json')
require(prior.get('source_commit') == SOURCE and prior.get('harness_commit') == SOURCE
        and str(prior.get('run_id')) == RUN and str(prior.get('run_attempt')) == '1', 'Unexpected candidate evidence identity')
require(prior.get('runtime_success') is False and prior.get('problems') == []
        and prior.get('upload_scope_safe') is True, 'Expected intact partial startup evidence')
require(prior.get('focused_tests_passed') == 5 and prior.get('reused_capture_count') == 34,
        'Completed candidate tests or retained beta.2 captures are missing')
audit = read(INPUT / 'build/ci/archive-audit.json')
require(isinstance(audit, list) and len(audit) == 1 and audit[0]['source_commit'] == SOURCE
        and audit[0]['sha256'] == JAR_SHA and audit[0]['bytes'] == 950191
        and audit[0]['private_recordings_bundled'] is False and audit[0]['test_harness_excluded'] is True,
        'The original candidate audit is missing or differs')
previous_jar = INPUT / 'build/libs' / JAR_NAME
require(previous_jar.stat().st_size == 950191 and digest(previous_jar) == JAR_SHA, 'Candidate JAR bytes changed')
with zipfile.ZipFile(previous_jar) as archive:
    manifest = archive.read('META-INF/MANIFEST.MF').decode().replace('\r\n', '\n').replace('\n ', '')
    require('Build-Commit: ' + SOURCE in manifest, 'Candidate manifest source differs')

tests = failures = errors = skipped = 0
for path in sorted((INPUT / 'build/test-results/test').glob('TEST-*.xml')):
    suite = ET.parse(path).getroot()
    tests += int(suite.get('tests', '0'))
    failures += int(suite.get('failures', '0'))
    errors += int(suite.get('errors', '0'))
    skipped += int(suite.get('skipped', '0'))
require(tests == 5 and not (failures or errors or skipped), 'Original candidate focused tests did not all pass')
failure = read(INPUT / 'build/ci/battle/failure.json')
require(failure.get('phase') == 0 and failure.get('starts') == 0 and failure.get('startupReady') is False
        and failure.get('audioObservation', {}).get('overlapSamples') == 0
        and failure.get('audioObservation', {}).get('vanillaPlayingSamples') == 1,
        'The retained partial attempt is not the diagnosed pre-ownership startup observation')

relocated = []
for entry in prior['captures']:
    if entry.get('status') != 'captured':
        continue  # Missing earlier checkpoints remain missing in the original index.
    shot = entry['screenshot']
    source_path = safe_relative(entry.get('screenshot_path', shot['path']))
    record_path = safe_relative(entry['result'])
    require(source_path.parts[:2] == ('build', 'ci') and record_path.parts[:2] == ('build', 'ci'), 'Capture outside evidence')
    require(digest(INPUT / source_path) == shot['sha256'], 'Original capture bytes changed')
    record = read(INPUT / record_path)
    require(record['sourceCommit'] == entry['source_commit']
            and str(record['runId']) == str(entry['run_id'])
            and record.get('harnessCommit', record['sourceCommit']) == entry['harness_commit']
            and record.get('screenshot') == shot, 'Original capture provenance changed')
    relocated.append(dict(entry,
        original_result=str(record_path), result=str((PRESERVED / record_path).relative_to(ROOT)),
        original_screenshot_path=str(source_path), screenshot_path=str((PRESERVED / source_path).relative_to(ROOT)),
        reused_from_prior_run=True))
require(len(relocated) == 35, 'Expected 34 historical captures and one original failed-startup capture')

require(not PRESERVED.exists(), 'Refusing to overwrite preserved evidence')
preserved_files = []
for directory in (INPUT / 'build/ci', INPUT / 'build/reports', INPUT / 'build/test-results'):
    if not directory.exists():
        continue
    for source in sorted(path for path in directory.rglob('*') if path.is_file()):
        relative = source.relative_to(INPUT)
        require(source.suffix.lower() not in {'.jar', '.zip', '.mp3', '.ogg', '.wav', '.exe', '.dll', '.so'},
                'Unexpected audio/archive/executable in prior evidence')
        checksum = digest(source)
        target = PRESERVED / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source, target)
        require(digest(target) == checksum, 'Evidence changed during retention')
        preserved_files.append({'original_path': str(relative), 'path': str(target.relative_to(ROOT)),
                                'sha256': checksum, 'bytes': source.stat().st_size})

# Keep the exact built binary and completed test reports. Nothing is rebuilt or rerun.
(ROOT / 'build/libs').mkdir(parents=True, exist_ok=True)
shutil.copyfile(previous_jar, ROOT / 'build/libs' / JAR_NAME)
require(digest(ROOT / 'build/libs' / JAR_NAME) == JAR_SHA, 'Candidate changed while copying')
for directory in ('build/test-results', 'build/reports'):
    shutil.copytree(INPUT / directory, ROOT / directory)
for name in ('archive-audit.json', 'baseline-regression.json'):
    shutil.copyfile(INPUT / 'build/ci' / name, OUT / name)
record = {
    'success': True, 'source_commit': SOURCE, 'harness_commit': SOURCE, 'run_id': RUN, 'run_attempt': '1',
    'run_url': 'https://github.com/WeepingAngeIs/zC-R-M/actions/runs/' + RUN,
    'artifact_id': '15581400607', 'artifact_name': 'crmp-evidence-46833256843-1',
    'jar_sha256': JAR_SHA, 'jar_bytes': 950191, 'unit_tests_passed': 78,
    'historical_unit_test_scope': '78 tests from the retained beta.2 baseline, not beta.3 results',
    'candidate_focused_tests_passed': tests, 'candidate_tests_run_id': RUN, 'candidate_tests_source_commit': SOURCE,
    'original_captures_preserved': 35, 'preserved_directory': str(PRESERVED.relative_to(ROOT)),
    'preserved_files': preserved_files, 'captures': relocated, 'product_changed_files': changed,
    'baseline_regression': 'build/ci/baseline-regression.json',
    'resumed_by_harness_commit': os.environ['GITHUB_SHA'], 'resumed_in_run': os.environ['GITHUB_RUN_ID'],
    'scope': 'Exact beta.3 binary, five passing focused tests and audit reused. Prior startup failure remains a failure with its original trace and PNG. Historical beta.2 evidence remains historical.',
}
(OUT / 'reused-battle.json').write_text(json.dumps(record, indent=2) + '\n')
print('Reused the exact 950191-byte beta.3 JAR and five passing tests; retained 35 originals including the failed startup capture.')
