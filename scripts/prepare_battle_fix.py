"""Retain prior evidence and the observed beta.2 regression without rerunning it."""
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import shutil
import subprocess
import zipfile

if os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('CRMP_BATTLE_FIX') != 'true':
    raise SystemExit('The return-fix evidence path is restricted to the authorized free hosted workflow.')

ROOT = Path.cwd()
INPUT = ROOT / 'build/reuse/battle-baseline'
OUT = ROOT / 'build/ci'
RUN = '46809511208'
HARNESS = '3a59d493f6cb27e67deb61a8ed2cb635fefecfab'
SOURCE = 'fb86ebd759ea110932e7a0641b84aa5d00a14d11'
JAR_SHA = 'ff450e9f8a81cb6d1fb080cf37f179e2d3b4b193ce4ff6efe0888cde248b2c04'
PRESERVED = OUT / ('reused-battle-' + RUN)


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def safe_relative(value):
    require(isinstance(value, str) and value and '\\' not in value, 'Invalid retained evidence path')
    path = PurePosixPath(value)
    require(not path.is_absolute() and '..' not in path.parts, 'Unsafe retained evidence path')
    return Path(*path.parts)


def digest(path):
    require(path.is_file() and not path.is_symlink(), 'Missing or linked evidence: ' + str(path))
    return hashlib.sha256(path.read_bytes()).hexdigest()


def read(path):
    digest(path)
    return json.loads(path.read_text())


changed = subprocess.run(['git', 'diff', '--name-only', HARNESS, 'HEAD', '--',
                          'src/main', 'gradle.properties', 'settings.gradle', 'scripts/generate_audio.py',
                          'src/test/resources'], check=True, text=True, stdout=subprocess.PIPE).stdout.splitlines()
require(set(changed) == {'src/main/java/dev/anya/crmp/client/ClientRuntime.java', 'gradle.properties'},
        'Product changes extend beyond the authorized ambient-return fix and candidate version: ' + str(changed))
prior = read(INPUT / 'build/ci/evidence-index.json')
require(prior.get('source_commit') == SOURCE and prior.get('harness_commit') == HARNESS
        and str(prior.get('run_id')) == RUN and str(prior.get('run_attempt')) == '1', 'Unexpected previous run identity')
require(prior.get('runtime_success') is True and prior.get('screenshots_complete') is True
        and prior.get('problems') == [] and prior.get('upload_scope_safe') is True, 'Previous evidence did not complete intact')
previous_jar = INPUT / 'build/libs/cobblemon-reactive-music-presets-0.1.0-beta.2.jar'
require(previous_jar.stat().st_size == 950141 and digest(previous_jar) == JAR_SHA, 'Previous candidate JAR changed')
with zipfile.ZipFile(previous_jar) as archive:
    manifest = archive.read('META-INF/MANIFEST.MF').decode().replace('\r\n', '\n').replace('\n ', '')
    require('Build-Commit: ' + SOURCE in manifest, 'Previous JAR source identity changed')
require(prior.get('reused_evidence', {}).get('unit_tests_passed') == 78, 'Previous 78-test baseline is missing')
require(len(prior.get('captures', [])) == 34, 'Previous original capture count changed')

relocated = []
for entry in prior['captures']:
    require(entry.get('status') == 'captured', 'An existing capture was not completed')
    shot = entry['screenshot']
    source_path = safe_relative(entry.get('screenshot_path', shot['path']))
    record_path = safe_relative(entry['result'])
    require(source_path.parts[:2] == ('build', 'ci') and record_path.parts[:2] == ('build', 'ci'), 'Capture points outside evidence')
    require(digest(INPUT / source_path) == shot['sha256'], 'Original screenshot bytes changed')
    record = read(INPUT / record_path)
    require(record['sourceCommit'] == entry['source_commit'] == SOURCE
            and str(record['runId']) == str(entry['run_id'])
            and record.get('harnessCommit', record['sourceCommit']) == entry['harness_commit'],
            'Original capture provenance disagrees with its index')
    require(record.get('screenshot') == shot, 'Original capture metadata changed')
    relocated.append(dict(entry,
        original_result=str(record_path), result=str((PRESERVED / record_path).relative_to(ROOT)),
        original_screenshot_path=str(source_path), screenshot_path=str((PRESERVED / source_path).relative_to(ROOT)),
        reused_from_prior_run=True))

sound = read(INPUT / 'build/ci/battle/sound-observations.json')
end = read(INPUT / 'build/ci/battle/battle-ended.json')
battle_ticks = [sample['tick'] for sample in sound['samples']
                if any(item.get('role') == 'battle' for item in sample['playing'])]
require(battle_ticks, 'Previous real battle audio observations are missing')
last_battle = max(battle_ticks)
old_ticks = sorted({sample['tick'] for sample in sound['samples'] if sample['tick'] > last_battle
                   and any(item.get('sound') == 'crmp_local:pewter' for item in sample['playing'])})
require(old_ticks, 'Previous trace does not contain the confirmed stale-ambient regression')
correct_sources = [event['tick'] for event in sound['events']
                   if event.get('kind') == 'PlayStreamingSourceEvent' and event.get('sound') == 'crmp_local:plains_night'
                   and event['tick'] > last_battle]
require(correct_sources, 'Previous settled nighttime return is missing')

require(not PRESERVED.exists(), 'Refusing to overwrite retained evidence')
files = set()
for directory in (INPUT / 'build/ci', INPUT / 'build/reports', INPUT / 'build/test-results'):
    if directory.exists():
        files.update(path for path in directory.rglob('*') if path.is_file())
preserved_files = []
for source in sorted(files):
    relative = source.relative_to(INPUT)
    require(source.suffix.lower() not in {'.jar', '.zip', '.mp3', '.ogg', '.wav', '.exe', '.dll', '.so'},
            'Unexpected audio/archive/executable in prior evidence')
    checksum = digest(source)
    target = PRESERVED / relative
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(source, target)
    require(digest(target) == checksum, 'Retained evidence changed during relocation')
    preserved_files.append({'original_path': str(relative), 'path': str(target.relative_to(ROOT)),
                            'sha256': checksum, 'bytes': source.stat().st_size})

OUT.mkdir(parents=True, exist_ok=True)
baseline = {
    'run_id': RUN, 'source_commit': SOURCE, 'harness_commit': HARNESS, 'jar_sha256': JAR_SHA,
    'client_battle_end_tick': end['ticks'], 'last_battle_playing_tick': last_battle,
    'stale_ambient_first_tick': old_ticks[0], 'stale_ambient_last_tick': old_ticks[-1],
    'stale_ambient_observed_ticks': len(old_ticks), 'correct_night_source_tick': min(correct_sources),
    'scope': 'Analysis of existing original CC0-fixture channel observations, not a rerun or a listening test.',
    'screenshot': None,
}
(OUT / 'baseline-regression.json').write_text(json.dumps(baseline, indent=2) + '\n')
record = {
    'success': True, 'source_commit': SOURCE, 'harness_commit': HARNESS, 'run_id': RUN, 'run_attempt': '1',
    'run_url': 'https://github.com/WeepingAngeIs/zC-R-M/actions/runs/' + RUN,
    'artifact_id': '15569912760', 'artifact_name': 'crmp-evidence-46809511208-1',
    'jar_sha256': JAR_SHA, 'jar_bytes': 950141, 'unit_tests_passed': 78,
    'original_captures_preserved': 34, 'preserved_directory': str(PRESERVED.relative_to(ROOT)),
    'preserved_files': preserved_files, 'captures': relocated,
    'product_changed_files': changed, 'baseline_regression': 'build/ci/baseline-regression.json',
    'resumed_by_harness_commit': os.environ['GITHUB_SHA'], 'resumed_in_run': os.environ['GITHUB_RUN_ID'],
    'scope': 'Historical beta.2 evidence only. It retains the observed return-priority defect and is not relabeled as a pass for the new candidate.',
}
(OUT / 'reused-battle.json').write_text(json.dumps(record, indent=2) + '\n')
print('Retained 34 original captures and previous results; beta.2 replayed the old track for', len(old_ticks), 'observed client ticks.')
