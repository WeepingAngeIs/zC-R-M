"""Index unmodified UI framebuffers and retain earlier scopes without rerunning them."""
import os
import re
import struct
from ui_common import *

require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('CRMP_UI_ONLY') == 'true', 'Hosted UI evidence only')
OUT = ROOT / 'build/ci'
UI = OUT / 'ui'
COMMIT, RUN, ATTEMPT = os.environ['GITHUB_SHA'], os.environ['GITHUB_RUN_ID'], os.environ['GITHUB_RUN_ATTEMPT']
RUN_URL = 'https://github.com/WeepingAngeIs/zC-R-M/actions/runs/' + RUN
ARTIFACT = 'crmp-evidence-' + RUN + '-' + ATTEMPT
problems, privacy, captures = [], [], []


def get(path, default=None):
    try:
        return read(path) if path.is_file() else ({} if default is None else default)
    except Exception as error:
        problems.append(str(path.relative_to(ROOT)) + ': ' + str(error))
        return {} if default is None else default


def png(path, shot):
    raw = path.read_bytes()
    require(raw[:8] == b'\x89PNG\r\n\x1a\n' and raw[12:16] == b'IHDR', 'Invalid PNG')
    require(list(struct.unpack('>II', raw[16:24])) == [shot['width'], shot['height']], 'PNG size differs')
    require(digest(path) == shot['sha256'], 'Original PNG changed')


OUT.mkdir(parents=True, exist_ok=True)
jar_verified = False
try:
    tested = candidate(); jar_verified = True
except Exception as error:
    tested = {}; problems.append(str(error))
jar = ROOT / 'build/libs' / JAR_NAME
reused = get(OUT / 'reused-ui.json')
summary = get(UI / 'runtime-result.json')
finished = get(UI / 'client/finished.json')
server = get(UI / 'server/server-finished.json')
preserved = get(UI / 'preserved-playback.json')
if not (reused.get('success') is True and reused.get('run_id') == BASE_RUN and reused.get('jar_sha256') == BASE_SHA
        and reused.get('original_captures_preserved') == 75 and reused.get('portal_sources_unchanged') is True):
    problems.append('Missing unchanged portal source gate or prior evidence')
for old in reused.get('preserved_files', []):
    try:
        path = ROOT / safe_relative(old['path'])
        require(digest(path) == old['sha256'] and path.stat().st_size == old['bytes'], 'Retained bytes changed: ' + old['path'])
    except Exception as error:
        problems.append(str(error))
for old in reused.get('captures', []):
    entry = dict(old)
    try:
        png(ROOT / safe_relative(entry['screenshot_path']), entry['screenshot'])
    except Exception as error:
        entry.update(status='invalid screenshot', reason=str(error)); problems.append(str(error))
    captures.append(entry)
client = UI / 'client'
for name in list(CHECKPOINTS) + (['failure'] if (client / 'failure.json').exists() else []):
    path = client / (name + '.json')
    record = get(path)
    item = {'checkpoint': 'ui/' + name, 'result': str(path.relative_to(ROOT)) if path.exists() else None,
            'status': 'no screenshot', 'reason': 'Checkpoint not reached', 'reused_from_prior_run': False}
    shot = record.get('screenshot')
    if shot:
        try:
            expected_path = str((client / 'screenshots' / (name + '.png')).relative_to(ROOT))
            runtime = record.get('packagedRuntime', {})
            require(record.get('sourceCommit') == SOURCE and record.get('harnessCommit') == COMMIT
                    and str(record.get('runId')) == RUN and str(record.get('runAttempt')) == ATTEMPT
                    and runtime.get('jarSha256') == tested.get('sha256') and runtime.get('productCommit') == SOURCE,
                    'Wrong capture provenance')
            require(shot['path'] == expected_path, 'Wrong original image path')
            png(ROOT / safe_relative(expected_path), shot)
            if name != 'failure':
                size = [1280, 720] if name.startswith('normal-') else [854, 480]
                gui = [640, 360] if name.startswith('normal-') else [427, 240]
                expected_screen = 'in_world' if name.endswith('-world') else 'dev.anya.crmp.client.PresetScreen'
                require([shot['width'], shot['height']] == size and [shot['guiWidth'], shot['guiHeight']] == gui
                        and shot['screen'] == expected_screen and shot.get('completedRenderFramesWaited', 0) >= 3,
                        'Wrong UI frame context or size')
                if name.endswith('-settings'):
                    comparison = shot.get('outsidePanelComparison', {})
                    require(comparison.get('success') is True and comparison.get('sampledPixels', 0) >= 1000
                            and comparison.get('within30RgbSumFraction', 0) >= .85, 'Outside-panel world did not remain visible')
                if name.endswith('-selected'):
                    require(record.get('selectedPreset') == 'standalone' and record.get('selectionPending') is False,
                            'Native keyboard selection not observed')
            item.update(status='captured', reason=None, screenshot=shot, screenshot_path=expected_path,
                        source_commit=SOURCE, harness_commit=COMMIT, run_id=RUN, run_attempt=ATTEMPT,
                        run_url=RUN_URL, packaged_jar_sha256=tested.get('sha256'),
                        scope='Unmodified actual framebuffer from native configuration UI. No portal/battle/audio claim from these images.')
        except Exception as error:
            item.update(status='invalid screenshot', reason=str(error)); problems.append(name + ': ' + str(error))
    captures.append(item)
new_count = sum(c['status'] == 'captured' and not c['reused_from_prior_run'] for c in captures)
reviews = finished.get('sizeReviews', [])
if not (summary.get('success') is True and finished.get('success') is True and server.get('success') is True
        and preserved.get('success') is True and all(preserved.get('unchanged_classes', {}).values())
        and len(reviews) == 2 and new_count == 8 and finished.get('selectedPreset') == 'auto'):
    problems.append('Native normal/compact UI case incomplete; see original logs and failure frame')
labels = {'Automatic', 'Unyielding (local ZIP)', 'Standalone fallback', 'Custom JSON', 'Server preset', 'Done'}
for r in reviews:
    if not (set(r.get('tabOrder', [])) == labels and r.get('allSixControlsFit') is True and r.get('worldTicksWhileOpen', 0) > 20
            and r.get('mouseChoice') == r.get('keyboardChoice') == 'standalone' and r.get('localChoiceRestored') is True):
        problems.append('Incomplete native input/readability review: ' + str(r))
for record in (finished, server):
    if record and (record.get('sourceCommit') != SOURCE or str(record.get('runId')) != RUN):
        problems.append('Wrong current runtime record identity')
forbidden = {'.mp3', '.ogg', '.wav', '.flac', '.m4a', '.zip', '.7z', '.rar', '.exe', '.dll', '.so', '.dylib',
             '.bat', '.ps1', '.class', '.mca', '.mcr', '.dat', '.dat_old'}
secrets = [re.compile(r'gh[pousr]_[A-Za-z0-9]{20,}'), re.compile(r'github_pat_[A-Za-z0-9_]{20,}'),
           re.compile(r'-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----'),
           re.compile(r'\bAKIA[A-Z0-9]{16}\b'),
           re.compile(r'(?i)authorization:\s*(?:bearer|token)\s+[A-Za-z0-9._-]{16,}')]
checked = 0
for directory in (OUT, ROOT / 'build/libs', ROOT / 'build/reports', ROOT / 'build/test-results'):
    for path in directory.rglob('*'):
        if path.is_symlink(): privacy.append('Linked evidence: ' + str(path.relative_to(ROOT)))
        if not path.is_file(): continue
        checked += 1
        if path.suffix.lower() in forbidden or path.suffix.lower() == '.jar' and (path != jar or not jar_verified):
            privacy.append('Unexpected audio/archive/executable/world payload: ' + str(path.relative_to(ROOT)))
        if path.suffix.lower() in {'.json', '.jsonl', '.log', '.txt', '.xml', '.md', '.html', '.js'}:
            if any(pattern.search(path.read_text(errors='replace')) for pattern in secrets):
                privacy.append('Possible credential material: ' + str(path.relative_to(ROOT)))
problems += privacy
if os.environ.get('GITHUB_OUTPUT'):
    with open(os.environ['GITHUB_OUTPUT'], 'a') as output:
        output.write('upload_safe=' + ('false' if privacy else 'true') + '\n')
index = {'artifact_name': ARTIFACT, 'source_commit': SOURCE, 'harness_commit': COMMIT, 'run_id': RUN, 'run_attempt': ATTEMPT,
         'run_url': RUN_URL, 'runtime_success': not problems, 'tested_jar': tested, 'captures': captures,
         'new_capture_count': new_count, 'reused_capture_count': sum(c['status'] == 'captured' and c['reused_from_prior_run'] for c in captures),
         'size_reviews': reviews, 'playback_preserved': preserved, 'portal_reused_from_run': BASE_RUN,
         'trainer_reused_from_run': '46867473084', 'wild_and_pvp_reused_from_run': '46850547033',
         'dependencies': summary.get('dependencies', []), 'server_timing': server,
         'candidate_unit_tests_executed_this_run': 0, 'privacy_scope_files_checked': checked, 'upload_scope_safe': not privacy,
         'problems': problems, 'historical_visual_limits': reused.get('historical_visual_limits', []),
         'limitations': summary.get('limitations', ['Runtime incomplete; no passing UI claim.']),
         'headless_checks': [{'scenario': 'Exact candidate, dependency pins and unchanged playback bytecode', 'screenshot': None,
                              'evidence': 'archive-audit.json, ui/dependencies.json, ui/preserved-playback.json'},
                             {'scenario': 'Prior original bytes and test history', 'screenshot': None, 'evidence': 'reused-ui.json'}]}
write(OUT / 'evidence-index.json', index)
lines = ['# Exact beta.5 in-world configuration UI evidence', '', f'- Run: [{RUN}, attempt {ATTEMPT}]({RUN_URL})',
         f'- Artifact: `{ARTIFACT}`', f'- Source/harness: `{SOURCE}`', f'- Exact candidate: `{JAR_NAME}`',
         '- SHA-256: `' + str(tested.get('sha256')) + '`; bytes: `' + str(tested.get('bytes')) + '`',
         '- UI verified: `' + str(index['runtime_success']) + '`', '',
         'Only CRMP in-world configuration was exercised. Native Escape → Mods → search → CRMP → Config uses the registered production factory; screen mouse/key input reaches the existing controls. No direct preset setter, factory invocation, button callback, private songpack or gameplay-state adapter is used.', '',
         '## Original screenshots', '', '| Scenario | Original PNG | Paired result |', '|---|---|---|']
for c in captures:
    if c['reused_from_prior_run']: continue
    image = '[PNG](' + c['screenshot_path'].removeprefix('build/ci/') + ')' if c['status'] == 'captured' else '**No screenshot**'
    record = '[JSON](' + c['result'].removeprefix('build/ci/') + ')' if c['result'] else 'Not reached'
    lines.append('| ' + c['checkpoint'] + ' | ' + image + ' | ' + record + ' |')
lines += ['', 'Frames are unmodified originals after three completed render frames. Each screen is paired with its native input/selection record. Outside-panel side strips are compared with the same-size original world frame; images still require visual readability review.', '',
          '## Retained scope and nonvisual checks', '',
          '- All 75 prior original PNGs and their raw results remain unchanged in the indexed retained directory. Portal evidence is beta.4; battle evidence is beta.3. No prior passing case was rerun.',
          '- [Playback class equality](ui/preserved-playback.json), [archive audit](archive-audit.json), and [original file hashes](reused-ui.json) have **no screenshot**.',
          '- Short dedicated-fixture timing has **no screenshot**, and is not a full-pack performance guarantee.', '', '## Remaining scope', '']
lines += ['- ' + item for item in index['limitations'] + index['historical_visual_limits']]
if problems: lines += ['', '## Problems', ''] + ['- ' + item for item in problems]
(OUT / 'EVIDENCE.md').write_text('\n'.join(lines) + '\n')
if os.environ.get('GITHUB_STEP_SUMMARY'):
    with open(os.environ['GITHUB_STEP_SUMMARY'], 'a') as output:
        output.write(f'\n## In-world UI visibility\n\nVerified: `{index["runtime_success"]}`. Artifact `{ARTIFACT}`; new originals {new_count}; retained originals {index["reused_capture_count"]}.\n')
if problems: raise SystemExit('\n'.join(problems))
