"""Retain 99 original captures and the exact beta.5 without rebuilding it."""
import os
import shutil
import subprocess
from pcm_output_common import *

require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('CRMP_PCM_OUTPUT') == 'true', 'Hosted mixed-output continuation only')
INPUT = ROOT / 'build/reuse/pcm-output-baseline'
OUT = ROOT / 'build/ci'
SAVED = OUT / ('reused-pcm-initial-' + BASE_RUN)
changed = subprocess.run(['git', 'diff', '--name-only', SOURCE, 'HEAD', '--', 'src/main', 'src/test',
                         'gradle.properties', 'settings.gradle', 'scripts/generate_audio.py', 'scripts/battle_smoke.py'],
                         check=True, text=True, stdout=subprocess.PIPE).stdout.splitlines()
require(not changed, 'Production, dependency or approved fixture inputs changed: ' + str(changed))
baseline_gradle = subprocess.run(['git', 'show', BASE_HARNESS + ':build.gradle'], check=True, text=True, stdout=subprocess.PIPE).stdout
require((ROOT / 'build.gradle').read_text() == baseline_gradle,
        'Runtime/dependency configuration changed after the initial mixed-output probe')
prior = read(INPUT / 'build/ci/evidence-index.json')
require(prior.get('source_commit') == SOURCE and prior.get('harness_commit') == BASE_HARNESS and prior.get('run_id') == BASE_RUN
        and prior.get('runtime_success') is False and prior.get('upload_scope_safe') is True
        and prior.get('new_capture_count') == 1 and prior.get('reused_capture_count') == 98,
        'Wrong exact-beta.5 initial capture diagnostic and retained prior evidence')
initial = read(INPUT / 'build/ci/pcm-output/runtime-result.json')
require(initial['success'] is False and initial['harness_commit'] == BASE_HARNESS
        and 'actual device OpenAL Soft' in initial['error']
        and not (INPUT / 'build/ci/pcm-output/mixed-output.wav').exists(),
        'Expected only the original generic-device-query startup diagnostic, with no completed PCM')
initial_log = (INPUT / 'build/ci/pcm-output/client/openal.log').read_text()
require('Initialized backend "wave"' in initial_log and 'Opening playback device "Wave File Writer"' in initial_log,
        'Original diagnostic does not establish the bundled wave backend')
original_jar = INPUT / 'build/libs' / JAR_NAME
require(digest(original_jar) == JAR_SHA and original_jar.stat().st_size == JAR_BYTES, 'Original beta.5 JAR differs')
require(not SAVED.exists(), 'Refusing to overwrite original evidence')
captures, files = [], []
for old_capture in prior['captures']:
    if old_capture.get('status') != 'captured':
        continue
    source_path, record_path = safe_relative(old_capture['screenshot_path']), safe_relative(old_capture['result'])
    require(source_path.parts[:2] == ('build', 'ci') and record_path.parts[:2] == ('build', 'ci'), 'Original outside evidence')
    require(digest(INPUT / source_path) == old_capture['screenshot']['sha256'], 'Original screenshot changed')
    record = read(INPUT / record_path)
    require(record['sourceCommit'] == old_capture['source_commit'] and str(record['runId']) == str(old_capture['run_id'])
            and record.get('screenshot') == old_capture['screenshot'], 'Original provenance changed')
    captures.append(dict(old_capture, original_result=str(record_path), result=str((SAVED / record_path).relative_to(ROOT)),
                         original_screenshot_path=str(source_path), screenshot_path=str((SAVED / source_path).relative_to(ROOT)),
                         reused_from_prior_run=True))
require(len(captures) == 99, 'Expected all 99 retained original frames')
for directory in (INPUT / 'build/ci', INPUT / 'build/reports', INPUT / 'build/test-results'):
    for path in sorted(directory.rglob('*')):
        if not path.is_file():
            continue
        require(path.suffix.lower() not in {'.jar', '.zip', '.mp3', '.ogg', '.wav', '.exe', '.dll', '.so'}, 'Unexpected historical payload')
        target = SAVED / path.relative_to(INPUT)
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(path, target)
        require(digest(target) == digest(path), 'Historical bytes changed during retention')
        files.append({'path': str(target.relative_to(ROOT)), 'sha256': digest(target), 'bytes': target.stat().st_size})
(ROOT / 'build/libs').mkdir(parents=True, exist_ok=True)
require(not (ROOT / 'build/libs' / JAR_NAME).exists(), 'Refusing to replace a candidate')
shutil.copyfile(original_jar, ROOT / 'build/libs' / JAR_NAME)
shutil.copyfile(INPUT / 'build/ci/archive-audit.json', OUT / 'archive-audit.json')
candidate()
write(OUT / 'reused-pcm-output.json', {
    'success': True, 'source_commit': SOURCE, 'run_id': BASE_RUN, 'artifact_id': BASE_ARTIFACT,
    'jar_sha256': JAR_SHA, 'jar_bytes': JAR_BYTES, 'original_captures_preserved': 99,
    'captures': captures, 'preserved_files': files, 'preserved_directory': str(SAVED.relative_to(ROOT)),
    'production_changed_files': changed, 'exact_candidate_reused': True, 'production_rebuilt': False,
    'historical_visual_limits': prior.get('historical_visual_limits', []) + [
        'The retained initial PCM run 47017390550 stopped at the title screen because the probe queried the generic driver name; its one failure PNG is not ambient or waveform proof. The actual backend log already confirmed Wave File Writer.',
        'The retained rejoin disconnected frame contains an unselected LAN discovery advertisement despite its original automatic caption; the verified rejoin typed loopback and never selected that row.',
        'Exact beta.5 native wild/default/config/rejoin proof is retained; beta.4 portal and beta.3 trainer/wild-flee/PvP evidence retain their original candidate/run scope.'],
})
print('Retained exact beta.5 and 99 original PNGs; no completed test rerun.')
