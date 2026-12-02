"""Retain exact beta.3 failure and prior greens before building the narrow beta.4 fix."""
import os
import shutil
import subprocess
from battle_case_common import *

require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('CRMP_HANDOFF_FIX') == 'true', 'Hosted regression continuation only')
INPUT = ROOT / 'build/reuse/handoff-regression'
OUT = ROOT / 'build/ci'
SAVED = OUT / 'reused-dimension-regression-46934052356'
BASE = 'f4661cf574e11c902509c7dd5ef45e8878a7e3c5'
changed = subprocess.run(['git', 'diff', '--name-only', BASE, 'HEAD', '--', 'src/main', 'src/test',
                         'gradle.properties', 'settings.gradle', 'scripts/generate_audio.py'],
                         check=True, text=True, stdout=subprocess.PIPE).stdout.splitlines()
require(set(changed) == {'src/main/java/dev/anya/crmp/client/ClientRuntime.java', 'gradle.properties'},
        'Only the confirmed playback lifecycle fix and version may change production: ' + str(changed))
old_properties = subprocess.run(['git', 'show', BASE + ':gradle.properties'], check=True, text=True, stdout=subprocess.PIPE).stdout
require((ROOT / 'gradle.properties').read_text() == old_properties.replace('mod_version=0.1.0-beta.3', 'mod_version=0.1.0-beta.4'),
        'Only the candidate version may change dependency/build properties')
prior = read(INPUT / 'build/ci/evidence-index.json')
sound = read(INPUT / 'build/ci/handoff/client/sound-observations.json')
require(prior.get('source_commit') == SOURCE and prior.get('harness_commit') == BASE
        and prior.get('run_id') == '46934052356' and prior.get('runtime_success') is False
        and prior.get('upload_scope_safe') is True, 'Wrong original dimension regression')
require(sound.get('wrongAmbientSourceEvents') == 1 and sound.get('overlapSamples') == 0
        and sound.get('firstSources', {}).get('2', {}).get('sound') == 'crmp_local:pewter'
        and sound.get('dimensionSequence', [])[1]['dimension'] == 'minecraft:the_nether', 'Original stale-source regression missing')
require(prior.get('trainer_reused_from_run') == '46867473084' and prior.get('wild_and_pvp_reused_from_run') == '46850547033',
        'Retained native battle identities differ')
jar = INPUT / 'build/libs' / JAR_NAME
require(digest(jar) == JAR_SHA and jar.stat().st_size == JAR_BYTES, 'Original beta.3 candidate differs')
captures = []
for old in prior['captures']:
    if old.get('status') != 'captured':
        continue
    source_path = safe_relative(old['screenshot_path'])
    record_path = safe_relative(old['result'])
    require(source_path.parts[:2] == ('build', 'ci') and record_path.parts[:2] == ('build', 'ci'), 'Original outside evidence')
    require(digest(INPUT / source_path) == old['screenshot']['sha256'], 'Original PNG changed')
    record = read(INPUT / record_path)
    require(record['sourceCommit'] == old['source_commit'] and str(record['runId']) == str(old['run_id'])
            and record.get('harnessCommit', record['sourceCommit']) == old['harness_commit']
            and record.get('screenshot') == old['screenshot'], 'Original provenance changed')
    captures.append(dict(old, original_result=str(record_path), result=str((SAVED / record_path).relative_to(ROOT)),
                         original_screenshot_path=str(source_path), screenshot_path=str((SAVED / source_path).relative_to(ROOT)),
                         reused_from_prior_run=True))
require(len(captures) == 70, 'Expected 67 prior originals and three original regression captures')
require(not SAVED.exists(), 'Refusing to overwrite historical evidence')
files = []
for directory in (INPUT / 'build/ci', INPUT / 'build/reports', INPUT / 'build/test-results'):
    for path in sorted(directory.rglob('*')):
        if not path.is_file():
            continue
        require(path.suffix.lower() not in {'.jar', '.zip', '.mp3', '.ogg', '.wav', '.exe', '.dll', '.so'}, 'Unexpected prior payload')
        target = SAVED / path.relative_to(INPUT)
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(path, target)
        require(digest(target) == digest(path), 'Original evidence changed while retaining it')
        files.append({'path': str(target.relative_to(ROOT)), 'sha256': digest(target), 'bytes': target.stat().st_size})
write(OUT / 'reused-handoff.json', {
    'success': True, 'source_commit': SOURCE, 'harness_commit': BASE, 'run_id': '46934052356', 'run_attempt': '1',
    'artifact_id': '15637043034', 'jar_sha256': JAR_SHA, 'jar_bytes': JAR_BYTES,
    'original_captures_preserved': len(captures), 'captures': captures, 'preserved_files': files,
    'preserved_directory': str(SAVED.relative_to(ROOT)), 'trainer_forfeit_reused': True, 'wild_and_pvp_reused': True,
    'production_changed_files': changed, 'candidate_built_in_this_run': False,
    'historical_beta3_tests_passed': 5, 'historical_beta3_tests_run': '46833256843', 'historical_beta2_tests_passed': 78,
    'historical_visual_limits': prior.get('historical_visual_limits', []) + [
        'Run 46934052356 failure.png is the original ReceivingLevelScreen during the stale Nether source; it is not a successful destination view.'],
    'scope': 'Historical beta.3 trainer/wild/PvP, five focused tests and original dimension regression. These are not beta.4 battle/test passes. No completed gameplay case is rerun.',
})
write(OUT / 'dimension-regression.json', {
    'original_run': '46934052356', 'original_harness_commit': BASE, 'original_product_commit': SOURCE, 'original_jar_sha256': JAR_SHA,
    'wrong_ambient_source_events': 1, 'overlap_samples': 0, 'first_nether_source': 'crmp_local:pewter',
    'source_trace': str((SAVED / 'build/ci/handoff/client/sound-observations.json').relative_to(ROOT)),
    'scope': 'Actual native portal transition on beta.3 restarted the outgoing track before the next context poll. No screenshot proves this audio assertion.',
})
print('Retained beta.3 native battle evidence, original setup diagnostic and actual dimension regression; 70 original PNGs.')
