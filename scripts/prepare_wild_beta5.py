"""Retain 93 original captures and the exact beta.5 without rebuilding it."""
import os
import shutil
import subprocess
from wild_beta5_common import *

require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('CRMP_WILD_BETA5') == 'true', 'Hosted wild-beta.5 continuation only')
INPUT = ROOT / 'build/reuse/wild-beta5-baseline'
OUT = ROOT / 'build/ci'
SAVED = OUT / ('reused-rejoin-' + BASE_RUN)
changed = subprocess.run(['git', 'diff', '--name-only', SOURCE, 'HEAD', '--', 'src/main', 'src/test',
                         'gradle.properties', 'settings.gradle', 'scripts/generate_audio.py', 'scripts/battle_smoke.py'],
                         check=True, text=True, stdout=subprocess.PIPE).stdout.splitlines()
require(not changed, 'Production, dependency or approved fixture inputs changed: ' + str(changed))
baseline_gradle = subprocess.run(['git', 'show', BASE_HARNESS + ':build.gradle'], check=True, text=True, stdout=subprocess.PIPE).stdout
old = "            systemProperty 'crmp.battleCases', project.findProperty('crmpHandoffOnly') == 'true' || project.findProperty('crmpUiOnly') == 'true' ? 'false' : project.findProperty('crmpBattleCases') ?: 'false'\n"
new = old.replace("project.findProperty('crmpHandoffOnly')", "project.findProperty('crmpWildBeta5') == 'true' || project.findProperty('crmpHandoffOnly')")
new += "            systemProperty 'crmp.wildBeta5', project.findProperty('crmpWildBeta5') ?: 'false'\n"
require(baseline_gradle.count(old) == 1 and (ROOT / 'build.gradle').read_text() == baseline_gradle.replace(old, new),
        'Only the separate wild observer dispatch may differ in runtime/dependency configuration')
prior = read(INPUT / 'build/ci/evidence-index.json')
require(prior.get('source_commit') == SOURCE and prior.get('harness_commit') == BASE_HARNESS and prior.get('run_id') == BASE_RUN
        and prior.get('runtime_success') is True and prior.get('upload_scope_safe') is True
        and prior.get('new_capture_count') == 5 and prior.get('reused_capture_count') == 88,
        'Wrong exact-beta.5 rejoin and retained prior evidence')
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
require(len(captures) == 93, 'Expected all 93 retained original frames')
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
write(OUT / 'reused-wild-beta5.json', {
    'success': True, 'source_commit': SOURCE, 'run_id': BASE_RUN, 'artifact_id': BASE_ARTIFACT,
    'jar_sha256': JAR_SHA, 'jar_bytes': JAR_BYTES, 'original_captures_preserved': 93,
    'captures': captures, 'preserved_files': files, 'preserved_directory': str(SAVED.relative_to(ROOT)),
    'production_changed_files': changed, 'exact_candidate_reused': True, 'production_rebuilt': False,
    'historical_visual_limits': prior.get('historical_visual_limits', []) + [
        'The retained rejoin disconnected frame contains an unselected LAN discovery advertisement despite its original automatic caption; the verified rejoin typed loopback and never selected that row.',
        'Exact beta.5 default/config/rejoin proof is retained; beta.4 portal and beta.3 trainer/wild-flee/PvP evidence retain their original candidate/run scope.'],
})
print('Retained exact beta.5 and 93 original PNGs; no completed test rerun.')
