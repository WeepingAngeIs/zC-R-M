"""Retain exact beta.5, 87 prior originals and the original startup diagnostic."""
import os
import shutil
import subprocess
from rejoin_common import *

require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('CRMP_REJOIN_ONLY') == 'true', 'Hosted rejoin continuation only')
INPUT = ROOT / 'build/reuse/rejoin-baseline'
OUT = ROOT / 'build/ci'
SAVED = OUT / ('reused-rejoin-attempt-' + INPUT_RUN)
changed = subprocess.run(['git', 'diff', '--name-only', SOURCE, 'HEAD', '--', 'src/main', 'src/test',
                         'gradle.properties', 'settings.gradle', 'scripts/generate_audio.py', 'scripts/battle_smoke.py'],
                         check=True, text=True, stdout=subprocess.PIPE).stdout.splitlines()
require(not changed, 'Production, dependency or approved fixture inputs changed: ' + str(changed))
baseline_gradle = subprocess.run(['git', 'show', BASE_HARNESS + ':build.gradle'], check=True, text=True, stdout=subprocess.PIPE).stdout
# Only observer dispatch is added; all actual runtime/dependency/isolation inputs stay exact.
expected_gradle = baseline_gradle.replace(
    "            systemProperty 'crmp.uiServer', project.findProperty('crmpUiOnly') ?: 'false'\n",
    "            systemProperty 'crmp.uiServer', project.findProperty('crmpRejoinOnly') == 'true' ? 'false' : project.findProperty('crmpUiOnly') ?: 'false'\n"
    "            systemProperty 'crmp.rejoinServer', project.findProperty('crmpRejoinOnly') ?: 'false'\n").replace(
    "            systemProperty 'crmp.uiVisibility', project.findProperty('crmpUiOnly') ?: 'false'\n",
    "            systemProperty 'crmp.uiVisibility', project.findProperty('crmpRejoinOnly') == 'true' ? 'false' : project.findProperty('crmpUiOnly') ?: 'false'\n"
    "            systemProperty 'crmp.rejoin', project.findProperty('crmpRejoinOnly') ?: 'false'\n")
require((ROOT / 'build.gradle').read_text() == expected_gradle, 'Unexpected build/dependency change')
prior = read(INPUT / 'build/ci/evidence-index.json')
require(prior.get('source_commit') == SOURCE and prior.get('harness_commit') == INPUT_HARNESS and prior.get('run_id') == INPUT_RUN
        and prior.get('runtime_success') is False and prior.get('upload_scope_safe') is True
        and prior.get('new_capture_count') == 1 and prior.get('reused_capture_count') == 87,
        'Wrong original startup diagnostic and retained completed evidence')
original_reuse = read(INPUT / 'build/ci/reused-rejoin.json')
require(original_reuse.get('success') is True and original_reuse.get('run_id') == BASE_RUN
        and original_reuse.get('original_captures_preserved') == 87, 'Completed prior evidence not retained')
failed = read(INPUT / 'build/ci/rejoin/client/failure.json')
require(failed.get('phase') == 0 and failed.get('hasWorld') is False and failed.get('hasConnection') is False
        and failed.get('audioObservation', {}).get('logins') == 0, 'Startup diagnostic unexpectedly includes a live-session test')
original_jar = INPUT / 'build/libs' / JAR_NAME
require(digest(original_jar) == JAR_SHA and original_jar.stat().st_size == JAR_BYTES, 'Original beta.5 JAR differs')
require(not SAVED.exists(), 'Refusing to overwrite original evidence')
captures, files = [], []
for old in prior['captures']:
    if old.get('status') != 'captured':
        continue
    source_path, record_path = safe_relative(old['screenshot_path']), safe_relative(old['result'])
    require(source_path.parts[:2] == ('build', 'ci') and record_path.parts[:2] == ('build', 'ci'), 'Original outside evidence')
    require(digest(INPUT / source_path) == old['screenshot']['sha256'], 'Original screenshot changed')
    record = read(INPUT / record_path)
    require(record['sourceCommit'] == old['source_commit'] and str(record['runId']) == str(old['run_id'])
            and record.get('screenshot') == old['screenshot'], 'Original provenance changed')
    captures.append(dict(old, original_result=str(record_path), result=str((SAVED / record_path).relative_to(ROOT)),
                         original_screenshot_path=str(source_path), screenshot_path=str((SAVED / source_path).relative_to(ROOT)),
                         reused_from_prior_run=True))
require(len(captures) == 88, 'Expected 87 prior originals and the original startup diagnostic')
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
write(OUT / 'reused-rejoin.json', {
    'success': True, 'source_commit': SOURCE, 'run_id': INPUT_RUN, 'artifact_id': INPUT_ARTIFACT, 'prior_completed_run': BASE_RUN,
    'jar_sha256': JAR_SHA, 'jar_bytes': JAR_BYTES, 'original_captures_preserved': 88,
    'captures': captures, 'preserved_files': files, 'preserved_directory': str(SAVED.relative_to(ROOT)),
    'production_changed_files': changed, 'exact_candidate_reused': True,
    'historical_visual_limits': prior.get('historical_visual_limits', []) + ['Run 46993537887 stopped at the title screen before any login: its original failure frame is startup-diagnostic context, not a disconnect/rejoin pass.'],
    'scope': 'Unchanged exact beta.5, all 87 prior originals and the original failed startup frame/logs. Default/UI proof is reused, portal remains beta.4 and battles beta.3. No completed matrix repeated.',
    'screenshot': None,
})
print('Reused exact beta.5 and preserved 87 prior originals plus the original startup diagnostic; no production rebuild.')
