"""Consolidate real battle evidence with unchanged prior captures and exact JAR provenance."""
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import struct
import xml.etree.ElementTree as ET

if os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('CRMP_BATTLE_ONLY') != 'true':
    raise SystemExit('Battle evidence indexing is restricted to the explicit free hosted workflow path.')

ROOT = Path.cwd()
OUT = ROOT / 'build/ci'
BATTLE = OUT / 'battle'
OUT.mkdir(parents=True, exist_ok=True)
FIX = os.environ.get('CRMP_BATTLE_FIX') == 'true'
RESUME = os.environ.get('CRMP_BATTLE_FIX_RESUME') == 'true'
SOURCE = '60128be9aeade136d8dbe5ab55cb435e77d27312' if RESUME else os.environ['GITHUB_SHA'] if FIX else 'fb86ebd759ea110932e7a0641b84aa5d00a14d11'
JAR_NAME = 'cobblemon-reactive-music-presets-0.1.0-beta.3.jar' if FIX else 'cobblemon-reactive-music-presets-0.1.0-beta.2.jar'
JAR_SHA256 = 'a35dbe21cc479a8783d5bffcbc52b24e850c4623d5948df02dbac782d8905e80' if RESUME else 'ff450e9f8a81cb6d1fb080cf37f179e2d3b4b193ce4ff6efe0888cde248b2c04'
JAR_BYTES = 950141
BASELINE_RUN = '46833256843' if RESUME else '46809511208' if FIX else '46736208923'
BASELINE_SHOTS = 35 if RESUME else 34 if FIX else 26
COMMIT = os.environ['GITHUB_SHA']
RUN = os.environ['GITHUB_RUN_ID']
ATTEMPT = os.environ['GITHUB_RUN_ATTEMPT']
RUN_URL = f'https://github.com/WeepingAngeIs/zC-R-M/actions/runs/{RUN}'
ARTIFACT_NAME = f'crmp-evidence-{RUN}-{ATTEMPT}'
REQUIRED = ['battle-menu', 'battle-pre-ambient', 'battle-active', 'battle-priority',
            'battle-move-ui', 'battle-choice-clicked', 'battle-ambient-return', 'battle-return-menu']
problems = []


def relative(path):
    return str(path.relative_to(ROOT))


def read_json(path, fallback):
    try:
        if not path.is_file() or path.is_symlink():
            return fallback
        return json.loads(path.read_text(encoding='utf-8'))
    except (OSError, UnicodeError, json.JSONDecodeError) as error:
        problems.append(f'Cannot read {relative(path)}: {error}')
        return fallback


def safe_path(value):
    if not isinstance(value, str) or not value or '\\' in value:
        raise ValueError('Invalid evidence path')
    path = PurePosixPath(value)
    if path.is_absolute() or '..' in path.parts or '.' in path.parts:
        raise ValueError('Unsafe evidence path')
    return ROOT / Path(*path.parts)


def file_digest(path):
    if not path.is_file() or path.is_symlink():
        raise ValueError('Evidence file is missing or linked: ' + relative(path))
    return hashlib.sha256(path.read_bytes()).hexdigest()


def verify_png(path, shot):
    actual = file_digest(path)
    raw = path.read_bytes()
    if len(raw) < 24 or raw[:8] != b'\x89PNG\r\n\x1a\n' or raw[12:16] != b'IHDR':
        raise ValueError('Capture has no valid PNG header')
    width, height = struct.unpack('>II', raw[16:24])
    if width < 1 or height < 1 or [width, height] != [shot.get('width'), shot.get('height')]:
        raise ValueError('Capture dimensions disagree with its checkpoint')
    if actual != shot.get('sha256'):
        raise ValueError('Original capture checksum differs from its checkpoint')


reused = read_json(OUT / ('reused-battle.json' if FIX else 'reused-beta2.json'), {})
summary = read_json(BATTLE / 'runtime-result.json', {'success': False})
finished = read_json(BATTLE / 'battle-finished.json', {})
sound = read_json(BATTLE / 'sound-observations.json', {})
if not reused.get('success') or reused.get('jar_sha256') != JAR_SHA256:
    problems.append('No verified pinned previous-evidence reuse record is available.')
if FIX:
    audit = read_json(OUT / 'archive-audit.json', [])
    JAR_SHA256 = None
    JAR_BYTES = 0
    if (isinstance(audit, list) and len(audit) == 1 and audit[0].get('source_commit') == SOURCE
            and audit[0].get('file') == 'build/libs/' + JAR_NAME):
        JAR_SHA256 = audit[0].get('sha256')
        JAR_BYTES = audit[0].get('bytes', 0)
    else:
        problems.append('New candidate has no matching archive audit for this build.')
jar = ROOT / 'build/libs' / JAR_NAME
jar_verified = False
try:
    if jar.stat().st_size != JAR_BYTES or file_digest(jar) != JAR_SHA256:
        raise ValueError('The current deliverable differs from the exact audited candidate JAR')
    jar_verified = True
except (OSError, ValueError) as error:
    problems.append(str(error))

for saved in reused.get('preserved_files', []):
    try:
        path = safe_path(saved['path'])
        if path.stat().st_size != saved['bytes'] or file_digest(path) != saved['sha256']:
            raise ValueError('Reused evidence changed after retention: ' + saved['path'])
    except (KeyError, OSError, ValueError) as error:
        problems.append(str(error))

captures = []
for saved in reused.get('captures', []):
    entry = dict(saved)
    try:
        verify_png(safe_path(saved['screenshot_path']), saved['screenshot'])
        entry['scope'] = 'Unchanged original capture from its listed earlier run; paths relocated only in this index.'
    except (KeyError, OSError, ValueError, struct.error) as error:
        entry.update(status='invalid screenshot', reason=str(error))
        problems.append(f'Reused {saved.get("checkpoint")}: {error}')
    captures.append(entry)

checkpoint_names = REQUIRED + (['failure'] if (BATTLE / 'failure.json').exists() else [])
for name in checkpoint_names:
    path = BATTLE / (name + '.json')
    record = read_json(path, {})
    shot = record.get('screenshot')
    entry = {'checkpoint': 'battle/' + name, 'result': relative(path) if path.exists() else None,
             'status': 'no screenshot', 'reason': 'The checkpoint was not reached or its capture did not complete.',
             'reused_from_prior_run': False}
    if shot:
        try:
            expected_path = 'build/ci/battle/screenshots/' + name + '.png'
            if shot.get('path') != expected_path:
                raise ValueError('Unexpected new screenshot path')
            verify_png(safe_path(expected_path), shot)
            if (record.get('sourceCommit') != SOURCE or record.get('harnessCommit') != COMMIT
                    or str(record.get('runId')) != RUN or str(record.get('runAttempt')) != ATTEMPT):
                raise ValueError('New capture belongs to a different product/harness/run')
            packaged = record.get('packagedRuntime', {})
            if (packaged.get('jarSha256') != JAR_SHA256 or packaged.get('productCommit') != SOURCE
                    or packaged.get('harnessCommit') != COMMIT):
                raise ValueError('New capture does not identify the exact packaged candidate JAR')
            entry.update(status='captured', reason=None, screenshot=shot,
                         screenshot_path=expected_path, source_commit=SOURCE, harness_commit=COMMIT,
                         run_id=RUN, run_attempt=ATTEMPT, run_url=RUN_URL,
                         packaged_jar_sha256=JAR_SHA256, runtime_source=record.get('runtimeSource'),
                         scope='Original framebuffer from the real hosted Cobblemon client; paired results establish audio state.')
        except (KeyError, OSError, ValueError, struct.error) as error:
            entry.update(status='invalid screenshot', reason=str(error))
            problems.append(f'{name}: {error}')
    captures.append(entry)

missing = [entry['checkpoint'] for entry in captures if entry.get('status') != 'captured'
           and entry['checkpoint'] != 'battle/failure']
if summary.get('success') is True:
    if (summary.get('source_commit') != SOURCE or summary.get('harness_commit') != COMMIT
            or str(summary.get('run_id')) != RUN or str(summary.get('run_attempt')) != ATTEMPT
            or summary.get('packaged_jar_sha256') != JAR_SHA256):
        problems.append('The successful runtime summary has different JAR/run provenance.')
    if summary.get('private_recordings_used') is not False:
        problems.append('The successful runtime summary does not confirm exclusion of private recordings.')
    if finished.get('success') is not True:
        problems.append('The driver reports success without a successful packaged-client completion record.')
    if not sound:
        problems.append('The successful battle scenario has no sound-observation results.')
    if missing:
        problems.append('Successful battle/runtime evidence is missing required captures: ' + ', '.join(missing))

regression_verified = not FIX
focused_tests = 0
if FIX:
    failures = errors = skipped = 0
    for path in sorted((ROOT / 'build/test-results/test').glob('TEST-*.xml')):
        try:
            suite = ET.parse(path).getroot()
            focused_tests += int(suite.get('tests', '0'))
            failures += int(suite.get('failures', '0'))
            errors += int(suite.get('errors', '0'))
            skipped += int(suite.get('skipped', '0'))
        except (ET.ParseError, OSError, ValueError) as error:
            problems.append('Cannot read focused regression results: ' + str(error))
    if focused_tests != 5 or failures or errors or skipped:
        problems.append('Focused interruption/boundary tests did not pass all five cases.')
    if summary.get('success') is True:
        battle_events = [event for event in sound.get('events', []) if event.get('role') == 'battle'
                         and event.get('kind') == 'PlayStreamingSourceEvent']
        battle_ticks = [sample['tick'] for sample in sound.get('samples', [])
                        if any(item.get('role') == 'battle' for item in sample.get('playing', []))]
        if not battle_events or not battle_ticks:
            problems.append('The regression evidence has no actual battle source/channel observations.')
        else:
            last_battle = max(battle_ticks)
            returning = [event for event in sound.get('events', []) if event.get('role') == 'ambient'
                         and event.get('kind') == 'PlayStreamingSourceEvent' and event.get('battleSourceEventsObserved', 0) > 0]
            stale_sources = [event for event in returning if event.get('sound') != 'crmp_local:plains_night']
            stale_samples = [sample for sample in sound.get('samples', []) if sample.get('battleSourceEventsObserved', 0) > 0
                             and any(item.get('role') == 'ambient' and item.get('sound') != 'crmp_local:plains_night'
                                     for item in sample.get('playing', []))]
            vanilla_after_ownership = [sample for sample in sound.get('samples', [])
                if sample.get('crmpSourceObserved') is True
                and any(item.get('role') == 'vanilla' for item in sample.get('playing', []))]
            overlapping = [sample for sample in sound.get('samples', []) if len(sample.get('playing', [])) > 1]
            regression_verified = (bool(returning) and not stale_sources and not stale_samples
                and sound.get('staleAmbientSourceEvents') == 0 and sound.get('staleAmbientPlayingSamples') == 0
                and sound.get('firstPostBattleSound') == 'crmp_local:plains_night'
                and sound.get('overlapSamples') == 0 and sound.get('vanillaPlayingSamples') == 0
                and not overlapping and not vanilla_after_ownership)
            if not regression_verified:
                problems.append('Independent source/channel review detected a stale return or missing strict regression coverage.')
            report = {
                'success': regression_verified, 'source_commit': SOURCE, 'harness_commit': COMMIT, 'run_id': RUN,
                'jar_sha256': JAR_SHA256, 'first_returning_sound': returning[0]['sound'] if returning else None,
                'first_returning_source_tick': returning[0]['tick'] if returning else None,
                'last_battle_playing_tick': last_battle,
                'gap_ticks': returning[0]['tick'] - last_battle if returning else None,
                'stale_ambient_source_events': len(stale_sources), 'stale_ambient_playing_samples': len(stale_samples),
                'overlap_samples': sound.get('overlapSamples'), 'channel_samples': sound.get('channelSamples'),
                'vanilla_playing_samples_after_crmp_source': len(vanilla_after_ownership),
                'pre_ownership_vanilla_playing_samples': sound.get('preOwnershipVanillaPlayingSamples', 0),
                'previous_regression': read_json(OUT / 'baseline-regression.json', {}),
                'screenshot': None,
                'scope': 'Independent review of actual hosted source events and channel samples; no screenshot or human listening proves this assertion.',
            }
            (BATTLE / 'return-regression.json').write_text(json.dumps(report, indent=2) + '\n')

# The workflow uploads only these evidence/report trees and the pinned product
# JAR. Generated fixture packs, dependency JARs, worlds and player state remain
# outside them. Scan for accidental binary media or common credential formats;
# filenames in errors are safe, and no matched credential value is printed.
forbidden_suffixes = {'.mp3', '.ogg', '.wav', '.flac', '.m4a', '.zip', '.7z', '.rar',
                      '.exe', '.dll', '.so', '.dylib', '.bat', '.ps1', '.class'}
secret_patterns = [re.compile(r'\bgh[pousr]_[A-Za-z0-9]{30,}\b'),
                   re.compile(r'\bgithub_pat_[A-Za-z0-9_]{30,}\b'),
                   re.compile(r'\bAKIA[A-Z0-9]{16}\b'),
                   re.compile(r'-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----')]
privacy_checked = 0
privacy_problems = []
for directory in (OUT, ROOT / 'build/libs', ROOT / 'build/reports', ROOT / 'build/test-results'):
    if not directory.exists():
        continue
    for path in directory.rglob('*'):
        if path.is_symlink():
            privacy_problems.append('Evidence contains a symbolic link: ' + relative(path))
            continue
        if not path.is_file():
            continue
        privacy_checked += 1
        if path.suffix.lower() in forbidden_suffixes or path.suffix.lower() == '.jar' and (path != jar or not jar_verified):
            privacy_problems.append('Unexpected audio/archive/executable in upload scope: ' + relative(path))
        if path.suffix.lower() in {'.log', '.json', '.jsonl', '.txt', '.xml', '.md', '.html', '.js'}:
            text = path.read_text(encoding='utf-8', errors='replace')
            if any(pattern.search(text) for pattern in secret_patterns):
                privacy_problems.append('Possible credential material in upload scope: ' + relative(path))
problems.extend(privacy_problems)
if os.environ.get('GITHUB_OUTPUT'):
    with open(os.environ['GITHUB_OUTPUT'], 'a') as output:
        output.write('upload_safe=' + ('false' if privacy_problems else 'true') + '\n')

preserved_directory = reused.get('preserved_directory', 'build/ci/reused-beta2-46736208923')
headless = [
    {'scenario': 'Exact production JAR and preserved evidence integrity',
     'evidence': ['build/ci/' + ('reused-battle.json' if FIX else 'reused-beta2.json'),
                  'build/ci/battle/runtime-result.json'] + (['build/ci/archive-audit.json'] if FIX else []),
     'reason': 'File hashes, source comparisons and loaded-mod assertions have no graphical output.'},
    {'scenario': 'Real battle lifecycle, audio ownership, vanilla suppression, and ambient return',
     'evidence': ['build/ci/battle/sound-observations.json', 'build/ci/battle/battle-ended.json',
                  'build/ci/battle/battle-finished.json', 'build/ci/battle/'],
     'reason': 'Nonvisual runtime observations; screenshots show the battle UI, not audible playback or overlap.'},
    {'scenario': 'Dedicated server and actual connected client fixture',
     'evidence': ['build/ci/battle/runtime-result.json', 'build/ci/battle/'],
     'reason': 'The dedicated server has no graphical screen. Its logs and server results are independent of client PNGs.'},
    {'scenario': 'Preserved 78 unit tests and prior dedicated-server/playlist checks',
     'evidence': [preserved_directory + '/build/ci/EVIDENCE.md'],
     'reason': 'Historical beta.2 results were retained without rerunning them. They are not results for the new candidate; their original run/source labels remain unchanged.',
     'reused_from_prior_run': True},
]
if FIX:
    headless += [
        {'scenario': 'Five focused interruption and boundary tests on this candidate' + (' (reused unchanged)' if RESUME else ''),
         'evidence': ['build/test-results/test/', 'build/reports/tests/test/'],
         'reason': 'JUnit results have no graphical screen. ' + ('These exact-candidate passes are retained from run 46833256843 without rerunning them.' if RESUME else 'Unrelated previously completed tests were not repeated.'),
         'reused_from_prior_run': RESUME,
         'source_commit': SOURCE, 'run_id': '46833256843' if RESUME else RUN,
         'run_url': 'https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46833256843' if RESUME else RUN_URL},
        {'scenario': 'Strict current-context return and zero stale source or playing channel',
         'evidence': ['build/ci/battle/return-regression.json', 'build/ci/battle/sound-observations.json',
                      'build/ci/baseline-regression.json'],
         'reason': 'Actual source events and OpenAL channel observations prove this regression check; the prior failure is derived from the retained beta.2 trace, with no rerun.'},
    ]
for check in headless:
    check.update(screenshot=None, status='no screenshot')
    if not check.get('reused_from_prior_run'):
        check.update(source_commit=SOURCE, harness_commit=COMMIT, run_id=RUN, run_url=RUN_URL)

index = {
    'artifact_name': ARTIFACT_NAME, 'source_commit': SOURCE, 'harness_commit': COMMIT,
    'run_id': RUN, 'run_attempt': ATTEMPT, 'run_url': RUN_URL,
    'tested_jar': {'file': 'build/libs/' + JAR_NAME, 'sha256': JAR_SHA256, 'bytes': JAR_BYTES,
                   'source_commit': SOURCE, 'rebuilt_in_this_run': FIX and not RESUME},
    'runtime_success': summary.get('success') is True and finished.get('success') is True and regression_verified,
    'return_regression_verified': regression_verified if FIX else None,
    'focused_tests_passed': focused_tests if FIX and focused_tests == 5 and not (failures or errors or skipped) else None,
    'focused_tests_reused': RESUME,
    'focused_tests_run_id': '46833256843' if RESUME else RUN if FIX else None,
    'runtime_result': 'build/ci/battle/runtime-result.json',
    'screenshots_complete': not missing and not problems,
    'new_capture_count': sum(entry['status'] == 'captured' and not entry['reused_from_prior_run'] for entry in captures),
    'reused_capture_count': sum(entry['status'] == 'captured' and entry['reused_from_prior_run'] for entry in captures),
    'captures': captures, 'headless_checks': headless,
    'reused_evidence': {key: value for key, value in reused.items() if key not in {'preserved_files', 'captures'}},
    'dependencies': summary.get('dependencies'),
    'privacy_scope_files_checked': privacy_checked,
    'upload_scope_safe': not privacy_problems,
    'problems': problems,
    'scope': [
        ('Production beta.3, its audit and five passing focused tests are reused unchanged from run 46833256843; only the separate observer/driver changed in this continuation.' if RESUME
         else 'Production beta.3 was built and audited in this free hosted run. The only production behavior change discards suspended ambient selection when external music takes ownership.'
         if FIX else 'Production beta.2 is the unchanged previously delivered JAR; only the hosted test harness changed.'),
        'New screenshots are original full Minecraft framebuffers from this real Cobblemon client run. Older captures retain their original runs, commits and checksums.',
        f'The {BASELINE_SHOTS} prior captures are unchanged and retain their own run/source labels. The earlier 78 unit tests and completed regression/playlist checks remain historical beta.2 evidence, not new-candidate passes.',
        'Any vanilla menu playback before the first CRMP source is retained separately. Zero-overlap assertions apply throughout; vanilla is forbidden from the first CRMP source onward.',
        'Exact Unyielding rule data is distinct from audio: hosted MP3/Ogg fixtures are newly synthesized short test tones without private recordings.',
        'No hearing, decoding or playback claim for Anya\'s actual local recordings follows from fixture results.',
        'OpenAL null audio driver: there was no human listening or physical speaker/microphone check.',
        'The new scenario uses real Cobblemon battle state, packets and user controls; screenshots alone do not prove the audio assertions.',
        'Disposable synthetic accounts/worlds only; no live/TEST installations, user player files or private soundtrack payloads.',
        'This is the pinned minimal compatibility fixture, not a test of the complete Unyielding pack or FancyMenu/private battle-pack configuration.',
    ],
}
(OUT / 'evidence-index.json').write_text(json.dumps(index, indent=2) + '\n')

version = 'beta.3' if FIX else 'beta.2'
lines = [f'# CRMP {version} real Cobblemon battle evidence', '',
         f'- Artifact: `{ARTIFACT_NAME}`', f'- Run: [{RUN}, attempt {ATTEMPT}]({RUN_URL})',
         f'- Tested product commit: `{SOURCE}`', f'- Test-harness commit: `{COMMIT}`',
         f'- Exact JAR: `{JAR_NAME}` ({JAR_BYTES} bytes)', f'- JAR SHA-256: `{JAR_SHA256}`',
         f'- Battle runtime completed: `{index["runtime_success"]}`',
         f'- Required original captures complete: `{index["screenshots_complete"]}`', '',
         ('The exact beta.3 candidate, audit and five passing tests from run 46833256843 were reused without rebuilding or rerunning completed checks. This run continues the unfinished real-battle scenario; the prior failed-startup trace and original PNG remain labelled as a failure.' if RESUME
          else 'The new beta.3 candidate was built on the free hosted runner and loaded as the exact packaged JAR in both client and server. Five focused tests accompany the real battle regression; prior beta.2 evidence remains historical.'
          if FIX else 'The exact previously delivered JAR was reused. No product rebuild, local launch, private recording or full-pack claim is implied.'), '',
         '## New real-client captures', '',
         '| Scenario | Original PNG | Paired runtime result | Actual run |', '|---|---|---|---|']
for entry in captures:
    if entry['reused_from_prior_run']:
        continue
    name = entry['checkpoint']
    shot = ('[PNG](' + entry['screenshot_path'].removeprefix('build/ci/') + ')') if entry['status'] == 'captured' else '**No screenshot**'
    result = ('[JSON](' + entry['result'].removeprefix('build/ci/') + ')') if entry.get('result') else 'Not reached'
    origin = f'[{RUN}]({RUN_URL})' if entry.get('run_id') else 'Not reached'
    lines.append(f'| {name} | {shot} | {result} | {origin} |')
lines += ['', 'The PNGs establish visual context and actual UI. Use the JSON observations and logs for battle state, music ownership and no-overlap assertions.',
          '', '## Preserved completed evidence', '',
          f'- Prior artifact: `crmp-evidence-{BASELINE_RUN}-1` (ID `{reused.get("artifact_id")}`).' + (' Its build, audit and five tests passed; its runtime failed before CRMP playback began. It is not relabelled as a battle pass.' if RESUME else ' Its workflow completed, but the beta.2 trace also preserves the now-confirmed stale-return defect.' if FIX else ''),
          f'- The old evidence is byte-for-byte unchanged under `{preserved_directory.removeprefix("build/ci/")}/`. Original JSON paths remain relative to that original archive; this index records their new locations.',
          f'- [Original complete evidence index]({preserved_directory.removeprefix("build/ci/")}/build/ci/EVIDENCE.md)', '',
          '| Original checkpoint | Preserved PNG | Original capture run |', '|---|---|---|']
for entry in captures:
    if not entry['reused_from_prior_run']:
        continue
    shot = ('[PNG](' + entry['screenshot_path'].removeprefix('build/ci/') + ')') if entry['status'] == 'captured' else '**No screenshot**'
    lines.append(f'| {entry["checkpoint"]} | {shot} | [{entry["run_id"]}]({entry["run_url"]}) |')
lines += ['', '## Checks with no screenshot', '']
for check in headless:
    lines.append(f'- **{check["scenario"]}: no screenshot.** {check["reason"]} Evidence: ' + ', '.join('`' + path + '`' for path in check['evidence']) + '.')
lines += ['', '## Scope and gaps', ''] + ['- ' + note for note in index['scope']]
if not index['runtime_success']:
    lines += ['', '## Incomplete runtime', '',
              'The new battle scenario did not complete successfully. Inspect `battle/runtime-result.json`, `battle/failure.json` when present, and the process logs. Missing checkpoints are not passes.']
if problems:
    lines += ['', '## Evidence problems', ''] + ['- ' + problem for problem in problems]
(OUT / 'EVIDENCE.md').write_text('\n'.join(lines) + '\n')
if os.environ.get('GITHUB_STEP_SUMMARY'):
    with open(os.environ['GITHUB_STEP_SUMMARY'], 'a') as output:
        output.write(f'\n## Exact {version} battle evidence\n\nArtifact: `{ARTIFACT_NAME}`. '
                     f'New original captures: {index["new_capture_count"]}/{len(REQUIRED)}; '
                     f'preserved originals: {index["reused_capture_count"]}/{BASELINE_SHOTS}. '
                     f'Battle completed: `{index["runtime_success"]}`. '
                     'See `build/ci/EVIDENCE.md` for per-capture provenance and nonvisual checks.\n')
if problems:
    raise SystemExit('\n'.join(problems))
