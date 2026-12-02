"""Retain all prior originals and forbid changes to the verified portal logic."""
import os
import re
import shutil
import subprocess
from ui_common import *

require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('CRMP_UI_ONLY') == 'true', 'Hosted UI continuation only')
INPUT = ROOT / 'build/reuse/ui-baseline'
OUT = ROOT / 'build/ci'
SAVED = OUT / ('reused-portal-' + BASE_RUN)
changed = subprocess.run(['git', 'diff', '--name-only', BASE_SOURCE, 'HEAD', '--', 'src/main', 'src/test',
                         'gradle.properties', 'settings.gradle', 'scripts/generate_audio.py'],
                         check=True, text=True, stdout=subprocess.PIPE).stdout.splitlines()
require(set(changed) == {'src/main/java/dev/anya/crmp/client/PresetScreen.java', 'gradle.properties'},
        'Only the confirmed screen obstruction and version may change production: ' + str(changed))
old = subprocess.run(['git', 'show', BASE_SOURCE + ':gradle.properties'], check=True, text=True, stdout=subprocess.PIPE).stdout
require((ROOT / 'gradle.properties').read_text() == old.replace('mod_version=0.1.0-beta.4', 'mod_version=0.1.0-beta.5'),
        'Dependency properties changed')
screens = [str(p.relative_to(ROOT)) for p in (ROOT / 'src/main/java').rglob('*.java')
           if re.search(r'extends\s+Screen\b', p.read_text())]
require(screens == ['src/main/java/dev/anya/crmp/client/PresetScreen.java'], 'Unexpected mod-owned screen inventory')
prior = read(INPUT / 'build/ci/evidence-index.json')
require(prior.get('source_commit') == BASE_SOURCE and prior.get('run_id') == BASE_RUN
        and prior.get('runtime_success') is True and prior.get('upload_scope_safe') is True
        and prior.get('dimension_handoff', {}).get('success') is True, 'Wrong green portal evidence')
jar = INPUT / 'build/libs' / BASE_JAR
require(digest(jar) == BASE_SHA and jar.stat().st_size == BASE_BYTES, 'Original beta.4 JAR differs')
captures = []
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
require(len(captures) == 75, 'Expected all 75 previous original captures')
require(not SAVED.exists(), 'Refusing to overwrite original evidence')
files = []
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
write(OUT / 'reused-ui.json', {
    'success': True, 'source_commit': BASE_SOURCE, 'run_id': BASE_RUN, 'artifact_id': BASE_ARTIFACT,
    'jar_sha256': BASE_SHA, 'jar_bytes': BASE_BYTES, 'original_captures_preserved': 75,
    'captures': captures, 'preserved_files': files, 'preserved_directory': str(SAVED.relative_to(ROOT)),
    'production_changed_files': changed, 'portal_sources_unchanged': True,
    'mod_owned_configuration_screens': screens,
    'historical_visual_limits': prior.get('historical_visual_limits', []),
    'scope': 'Portal pass remains beta.4; trainer/wild/PvP passes remain beta.3. All original files retained, no passing exercise rerun.',
})
print('Preserved all 75 original captures, portal/battle evidence, and unchanged playback sources.')
