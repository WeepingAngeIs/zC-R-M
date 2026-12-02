"""Retain green wild/PvP evidence and exact beta.3 before the new dimension-only fixture."""
import os
import shutil
import subprocess
import xml.etree.ElementTree as ET
import zipfile
from handoff_common import *

require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('CRMP_HANDOFF_ONLY') == 'true',
        'Native-exit reuse is restricted to the authorized hosted workflow.')
INPUT = ROOT / 'build/reuse/handoff-baseline'
OUT = ROOT / 'build/ci'
PRESERVED = OUT / ('reused-trainer-' + BASELINE_RUN)

# The build.gradle changes add only separate probe runs. Production is not built
# in this continuation; its source/resources/unit tests and artifact stay exact.
changed = subprocess.run(['git', 'diff', '--name-only', BASELINE_HARNESS, 'HEAD', '--',
    'src/main', 'src/test', 'gradle.properties', 'settings.gradle', 'scripts/generate_audio.py'],
    check=True, text=True, stdout=subprocess.PIPE).stdout.splitlines()
require(not changed, 'Production or completed-test inputs changed: ' + str(changed))
prior = read(INPUT / 'build/ci/evidence-index.json')
require(prior.get('source_commit') == SOURCE and prior.get('harness_commit') == BASELINE_HARNESS
        and str(prior.get('run_id')) == BASELINE_RUN and str(prior.get('run_attempt')) == '1', 'Wrong green evidence identity')
require(prior.get('runtime_success') is True and prior.get('problems') == []
        and prior.get('upload_scope_safe') is True, 'Baseline is not intact green evidence')
require(prior.get('focused_tests_reused') == 5 and prior.get('new_capture_count') == 5
        and prior.get('reused_capture_count') == 62, 'Completed native-exit evidence is missing')
require({case['case'] for case in prior.get('native_cases', []) if case.get('success') is True}
        == {'trainer-forfeit'} and prior.get('wild_and_pvp_reused_from_run') == '46850547033',
        'Trainer plus retained wild and PvP must already be passing')
audit = read(INPUT / 'build/ci/archive-audit.json')
require(len(audit) == 1 and audit[0]['source_commit'] == SOURCE and audit[0]['sha256'] == JAR_SHA
        and audit[0]['bytes'] == JAR_BYTES and audit[0]['private_recordings_bundled'] is False
        and audit[0]['test_harness_excluded'] is True, 'Candidate audit differs')
previous_jar = INPUT / 'build/libs' / JAR_NAME
require(previous_jar.stat().st_size == JAR_BYTES and digest(previous_jar) == JAR_SHA, 'Exact JAR differs')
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
require(tests == 5 and not (failures or errors or skipped), 'Five original candidate tests must remain green')

relocated = []
for entry in prior['captures']:
    require(entry.get('status') == 'captured', 'Baseline contains an unverified capture')
    shot = entry['screenshot']
    source_path = safe_relative(entry.get('screenshot_path', shot['path']))
    record_path = safe_relative(entry['result'])
    require(source_path.parts[:2] == ('build', 'ci') and record_path.parts[:2] == ('build', 'ci'), 'Capture outside evidence')
    require(digest(INPUT / source_path) == shot['sha256'], 'Original PNG changed')
    record = read(INPUT / record_path)
    require(record['sourceCommit'] == entry['source_commit'] and str(record['runId']) == str(entry['run_id'])
            and record.get('harnessCommit', record['sourceCommit']) == entry['harness_commit']
            and record.get('screenshot') == shot, 'Original capture provenance changed')
    relocated.append(dict(entry, original_result=str(record_path), result=str((PRESERVED / record_path).relative_to(ROOT)),
        original_screenshot_path=str(source_path), screenshot_path=str((PRESERVED / source_path).relative_to(ROOT)),
        reused_from_prior_run=True))
require(len(relocated) == BASELINE_CAPTURES, 'Expected all 67 original captures, including historical failures and limited early frames')
require(not PRESERVED.exists(), 'Refusing to overwrite retained originals')
preserved_files = []
for directory in (INPUT / 'build/ci', INPUT / 'build/reports', INPUT / 'build/test-results'):
    for path in sorted(directory.rglob('*')):
        if not path.is_file():
            continue
        require(path.suffix.lower() not in {'.jar', '.zip', '.mp3', '.ogg', '.wav', '.exe', '.dll', '.so'},
                'Unexpected audio/archive/executable in prior evidence')
        relative = path.relative_to(INPUT)
        checksum = digest(path)
        target = PRESERVED / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(path, target)
        require(digest(target) == checksum, 'Retention changed evidence')
        preserved_files.append({'original_path': str(relative), 'path': str(target.relative_to(ROOT)),
                                'sha256': checksum, 'bytes': path.stat().st_size})
(ROOT / 'build/libs').mkdir(parents=True, exist_ok=True)
shutil.copyfile(previous_jar, ROOT / 'build/libs' / JAR_NAME)
for directory in ('build/test-results', 'build/reports'):
    shutil.copytree(INPUT / directory, ROOT / directory)
for name in ('archive-audit.json', 'baseline-regression.json'):
    shutil.copyfile(INPUT / 'build/ci' / name, OUT / name)
write(OUT / 'reused-handoff.json', {
    'success': True, 'source_commit': SOURCE, 'harness_commit': BASELINE_HARNESS,
    'run_id': BASELINE_RUN, 'run_attempt': '1', 'artifact_id': BASELINE_ARTIFACT,
    'artifact_name': 'crmp-evidence-' + BASELINE_RUN + '-1', 'jar_sha256': JAR_SHA, 'jar_bytes': JAR_BYTES,
    'original_captures_preserved': len(relocated), 'preserved_directory': str(PRESERVED.relative_to(ROOT)),
    'preserved_files': preserved_files, 'captures': relocated, 'production_changed_files': changed,
    'candidate_focused_tests_passed': tests, 'candidate_tests_run_id': '46833256843',
    'historical_beta2_tests_passed': 78, 'wild_victory_reused': True, 'wild_and_pvp_reused': True, 'trainer_forfeit_reused': True,
    'historical_visual_review_commit': BASELINE_VISUAL_REVIEW,
    'historical_visual_limits': ['The primary PvP pre-ambient capture is a loading-terrain framebuffer.',
                                 'The primary PvP interaction-wheel capture precedes its visible overlay. Neither is relabelled as visual proof.'],
    'continued_by_harness_commit': os.environ['GITHUB_SHA'], 'continued_in_run': os.environ['GITHUB_RUN_ID'],
    'scope': 'Exact beta.3 JAR, five candidate tests, wild victory, wild flee and both PvP clients are retained without rerunning. Earlier beta.2 results and frame limitations retain their historical scope. Only the new native dimension handoff fixture runs.',
})
print('Reused exact beta.3, all completed native exits and tests, and 67 original captures; dimension handoff only remains to run.')
