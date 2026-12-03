"""Retain 100 original captures and the exact beta.5 without rebuilding it."""
import os
import shutil
import subprocess
from pcm_switch_common import *

require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('CRMP_PCM_SWITCH') == 'true', 'Hosted mixed-output continuation only')
INPUT = ROOT / 'build/reuse/pcm-switch-baseline'
OUT = ROOT / 'build/ci'
SAVED = OUT / ('reused-pcm-output-' + BASE_RUN)
changed = subprocess.run(['git', 'diff', '--name-only', SOURCE, 'HEAD', '--', 'src/main', 'src/test',
                         'gradle.properties', 'settings.gradle', 'scripts/generate_audio.py', 'scripts/battle_smoke.py'],
                         check=True, text=True, stdout=subprocess.PIPE).stdout.splitlines()
require(not changed, 'Production, dependency or approved fixture inputs changed: ' + str(changed))
baseline_gradle = subprocess.run(['git', 'show', BASE_HARNESS + ':build.gradle'], check=True, text=True, stdout=subprocess.PIPE).stdout
old = "            systemProperty 'crmp.pcmOutput', project.findProperty('crmpPcmOutput') ?: 'false'\n"
new = "            systemProperty 'crmp.pcmOutput', project.findProperty('crmpPcmSwitch') == 'true' ? 'false' : project.findProperty('crmpPcmOutput') ?: 'false'\n            systemProperty 'crmp.pcmSwitch', project.findProperty('crmpPcmSwitch') ?: 'false'\n"
require(baseline_gradle.count(old) == 1 and (ROOT / 'build.gradle').read_text() == baseline_gradle.replace(old, new),
        'Only separate PCM switch observer dispatch may change')
prior = read(INPUT / 'build/ci/evidence-index.json')
require(prior.get('source_commit') == SOURCE and prior.get('harness_commit') == BASE_HARNESS and prior.get('run_id') == BASE_RUN
        and prior.get('runtime_success') is True and prior.get('upload_scope_safe') is True
        and prior.get('new_capture_count') == 1 and prior.get('reused_capture_count') == 99,
        'Wrong exact-beta.5 completed mixed PCM and retained prior evidence')
prior_pcm = INPUT / 'build/ci/pcm-output/mixed-output.wav'
require(prior['captured_pcm_verified'] and prior['mixed_pcm']['success']
        and digest(prior_pcm) == PRIOR_PCM_SHA and prior_pcm.stat().st_size == 970796,
        'Original completed default PCM differs')
original_jar = INPUT / 'build/libs' / JAR_NAME
require(digest(original_jar) == JAR_SHA and original_jar.stat().st_size == JAR_BYTES, 'Original beta.5 JAR differs')
require(not SAVED.exists(), 'Refusing to overwrite original evidence')
captures, files, preserved_audio = [], [], []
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
require(len(captures) == 100, 'Expected all 100 retained original frames')
for directory in (INPUT / 'build/ci', INPUT / 'build/reports', INPUT / 'build/test-results'):
    for path in sorted(directory.rglob('*')):
        if not path.is_file():
            continue
        require(path.suffix.lower() not in {'.jar', '.zip', '.mp3', '.ogg', '.wav', '.exe', '.dll', '.so'} or path == prior_pcm, 'Unexpected historical payload')
        target = SAVED / path.relative_to(INPUT)
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(path, target)
        require(digest(target) == digest(path), 'Historical bytes changed during retention')
        item = {'path': str(target.relative_to(ROOT)), 'sha256': digest(target), 'bytes': target.stat().st_size}
        files.append(item)
        if path == prior_pcm: preserved_audio.append(item)
(ROOT / 'build/libs').mkdir(parents=True, exist_ok=True)
require(not (ROOT / 'build/libs' / JAR_NAME).exists(), 'Refusing to replace a candidate')
shutil.copyfile(original_jar, ROOT / 'build/libs' / JAR_NAME)
shutil.copyfile(INPUT / 'build/ci/archive-audit.json', OUT / 'archive-audit.json')
candidate()
write(OUT / 'reused-pcm-switch.json', {
    'success': True, 'source_commit': SOURCE, 'run_id': BASE_RUN, 'artifact_id': BASE_ARTIFACT,
    'jar_sha256': JAR_SHA, 'jar_bytes': JAR_BYTES, 'original_captures_preserved': 100,
    'captures': captures, 'preserved_files': files, 'preserved_audio': preserved_audio, 'preserved_directory': str(SAVED.relative_to(ROOT)),
    'production_changed_files': changed, 'exact_candidate_reused': True, 'production_rebuilt': False,
    'historical_visual_limits': prior.get('historical_visual_limits', []) + [
        'Run 47018236449 supplied the retained default-only 5.056-second original PCM; it did not exercise a native preset switch.'],
})
print('Retained exact beta.5 and 100 original PNGs; no completed test rerun.')
