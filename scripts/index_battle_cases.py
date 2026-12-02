"""Index original native-exit captures and independently review the channel traces."""
import json
import os
import re
import struct
from battle_case_common import *

TRAINER = os.environ.get('CRMP_TRAINER_ONLY') == 'true'
BASELINE_CAPTURES = 43
if TRAINER:
    from trainer_common import *

require(os.environ.get('GITHUB_ACTIONS') == 'true' and (os.environ.get('CRMP_BATTLE_CASES') == 'true' or TRAINER),
        'Native-case evidence belongs to the authorized hosted workflow')
OUT = ROOT / 'build/ci'
NATIVE = OUT / 'battle-cases'
OUT.mkdir(parents=True, exist_ok=True)
COMMIT = os.environ['GITHUB_SHA']
RUN = os.environ['GITHUB_RUN_ID']
ATTEMPT = os.environ['GITHUB_RUN_ATTEMPT']
RUN_URL = 'https://github.com/WeepingAngeIs/zC-R-M/actions/runs/' + RUN
ARTIFACT = 'crmp-evidence-' + RUN + '-' + ATTEMPT
problems = []


def get(path, default=None):
    try:
        return read(path) if path.is_file() else ({} if default is None else default)
    except Exception as error:
        problems.append(str(path.relative_to(ROOT)) + ': ' + str(error))
        return {} if default is None else default


def verify_png(path, shot):
    raw = path.read_bytes()
    require(len(raw) > 24 and raw[:8] == b'\x89PNG\r\n\x1a\n' and raw[12:16] == b'IHDR', 'Invalid original PNG')
    require(list(struct.unpack('>II', raw[16:24])) == [shot['width'], shot['height']], 'Original PNG dimensions differ')
    require(digest(path) == shot['sha256'], 'Original PNG checksum differs')


def provenance(record):
    return (record.get('sourceCommit') == SOURCE and record.get('harnessCommit') == COMMIT
            and str(record.get('runId')) == RUN and str(record.get('runAttempt')) == ATTEMPT
            and record.get('packagedRuntime', {}).get('jarSha256') == JAR_SHA
            and record.get('packagedRuntime', {}).get('productCommit') == SOURCE)


reused = get(OUT / ('reused-trainer.json' if TRAINER else 'reused-native-cases.json'))
summary = get(NATIVE / 'all-results.json')
if not (reused.get('success') is True and reused.get('jar_sha256') == JAR_SHA
        and reused.get('run_id') == BASELINE_RUN and reused.get('original_captures_preserved') == BASELINE_CAPTURES):
    problems.append('Missing verified exact-candidate and original-evidence reuse record')
jar = ROOT / 'build/libs' / JAR_NAME
jar_verified = False
try:
    require(jar.stat().st_size == JAR_BYTES and digest(jar) == JAR_SHA, 'Exact candidate bytes differ')
    jar_verified = True
except Exception as error:
    problems.append(str(error))
for entry in reused.get('preserved_files', []):
    try:
        path = ROOT / safe_relative(entry['path'])
        require(path.stat().st_size == entry['bytes'] and digest(path) == entry['sha256'], 'Retained original changed: ' + entry['path'])
    except Exception as error:
        problems.append(str(error))

captures = []
for saved in reused.get('captures', []):
    entry = dict(saved)
    try:
        verify_png(ROOT / safe_relative(saved['screenshot_path']), saved['screenshot'])
        entry['scope'] = 'Unmodified original from its listed historical run; relocated paths only. Earlier failed checkpoints remain failed in their paired results.'
    except Exception as error:
        entry.update(status='invalid screenshot', reason=str(error))
        problems.append(str(error))
    captures.append(entry)

case_reviews = []
for case in CASES:
    case_dir = NATIVE / case
    result = get(case_dir / 'runtime-result.json')
    begun = get(case_dir / 'server/server-battle-started.json')
    ended = get(case_dir / 'server/server-battle-ended.json')
    identities = get(case_dir / 'battle-identity.json')
    client_reviews = []
    for role in roles(case):
        directory = case_dir / role
        names = checkpoints(case, role) + (['failure'] if (directory / 'failure.json').exists() else [])
        for name in names:
            path = directory / (name + '.json')
            record = get(path)
            entry = {'checkpoint': case + '/' + role + '/' + name,
                     'result': str(path.relative_to(ROOT)) if path.exists() else None,
                     'status': 'no screenshot', 'reason': 'Checkpoint not reached or capture failed',
                     'reused_from_prior_run': False}
            shot = record.get('screenshot')
            if shot:
                try:
                    expected = str((directory / 'screenshots' / (name + '.png')).relative_to(ROOT))
                    require(shot['path'] == expected and provenance(record), 'Capture JAR/run/path provenance differs')
                    verify_png(ROOT / safe_relative(expected), shot)
                    if TRAINER and name != 'failure':
                        expected_screen = 'in_world' if name in {'pre-ambient', 'ambient-return'} else 'com.cobblemon.mod.common.client.gui.battle.BattleGUI'
                        require(shot.get('capturedAfterCompletedRender') is True and shot.get('renderedFrames', 0) >= 3
                                and shot.get('screen') == expected_screen and shot.get('capturePhase') == record.get('phase'),
                                'Trainer visual checkpoint was not captured after rendering its intended screen')
                    entry.update(status='captured', reason=None, screenshot=shot, screenshot_path=expected,
                        source_commit=SOURCE, harness_commit=COMMIT, run_id=RUN, run_attempt=ATTEMPT,
                        run_url=RUN_URL, packaged_jar_sha256=JAR_SHA,
                        runtime_source=record.get('runtimeSource'),
                        scope='Original Minecraft framebuffer of this native case/participant. Audio assertions require the paired channel observations.')
                except Exception as error:
                    entry.update(status='invalid screenshot', reason=str(error))
                    problems.append(entry['checkpoint'] + ': ' + str(error))
            captures.append(entry)

        finished = get(directory / 'finished.json')
        active = get(directory / 'active.json')
        priority = get(directory / 'priority.json')
        returned = get(directory / 'ambient-return.json')
        sound = get(directory / 'sound-observations.json')
        events = sound.get('events', [])
        samples = sound.get('samples', [])
        native_event = 'cobblemon:battle.' + ('pvw' if case == 'wild-flee' else 'pvn' if case == 'trainer-forfeit' else 'pvp') + '.default'
        battle_events = [event for event in events if event.get('role') == 'battle' and event.get('kind') == 'PlayStreamingSourceEvent']
        returning = [event for event in events if event.get('role') == 'ambient'
                     and event.get('kind') == 'PlayStreamingSourceEvent' and event.get('battleSourceEventsObserved', 0) > 0]
        stale = [event for event in returning if event.get('sound') != 'crmp_local:plains_night']
        stale_samples = [sample for sample in samples if sample.get('battleSourceEventsObserved', 0) > 0
                         and any(item.get('role') == 'ambient' and item.get('sound') != 'crmp_local:plains_night'
                                 for item in sample.get('playing', []))]
        overlaps = [sample for sample in samples if len(sample.get('playing', [])) > 1]
        vanilla = [sample for sample in samples if sample.get('crmpSourceObserved') is True
                   and any(item.get('role') == 'vanilla' for item in sample.get('playing', []))]
        battle_ticks = [sample['tick'] for sample in samples if any(item.get('role') == 'battle' for item in sample.get('playing', []))]
        controls = sound.get('vanillaNegativeControls', [])
        missing = [name for name in checkpoints(case, role) if not any(
            shot['checkpoint'] == case + '/' + role + '/' + name and shot['status'] == 'captured' for shot in captures)]
        passed = bool(
            result.get('success') is True and finished.get('success') is True and provenance(finished) and provenance(sound)
            and active.get('battleId') and active.get('battleId') == begun.get('battleId') == ended.get('battleId')
            and priority.get('battlePriorityAcrossContextChange') is True and returned.get('oldBattleMusicInactive') is True
            and sound.get('battlePlayingSamples', 0) >= 100 and sound.get('menuPlayingSamples', 0) > 0
            and sound.get('ambientPlayingSamples', 0) > 0 and battle_events and battle_ticks and returning
            and all(event.get('sound') == native_event and event.get('resolvedSound') == 'crmp_ci:battle_loop' for event in battle_events)
            and not (stale or stale_samples or overlaps or vanilla or missing)
            and sound.get('overlapSamples') == 0 and sound.get('vanillaPlayingSamples') == 0
            and sound.get('staleAmbientSourceEvents') == 0 and sound.get('staleAmbientPlayingSamples') == 0
            and sound.get('firstPostBattleSound') == 'crmp_local:plains_night'
            and len(controls) == 2 and all(control.get('inactiveImmediately') is True for control in controls)
            and not sound.get('error'))
        report = {'success': passed, 'case': case, 'role': role, 'source_commit': SOURCE,
                  'harness_commit': COMMIT, 'run_id': RUN, 'jar_sha256': JAR_SHA, 'native_sound_event': native_event,
                  'battle_id': active.get('battleId'), 'channel_samples': sound.get('channelSamples', 0),
                  'battle_playing_samples': sound.get('battlePlayingSamples', 0),
                  'first_returning_sound': returning[0]['sound'] if returning else None,
                  'first_returning_tick': returning[0]['tick'] if returning else None,
                  'last_battle_playing_tick': max(battle_ticks) if battle_ticks else None,
                  'stale_sources': len(stale), 'stale_playing_samples': len(stale_samples),
                  'overlap_samples': len(overlaps), 'vanilla_after_first_crmp_source': len(vanilla),
                  'pre_ownership_vanilla_samples': sound.get('preOwnershipVanillaPlayingSamples', 0),
                  'required_captures_missing': missing, 'screenshot': None,
                  'scope': 'Independent review of actual native source events and OpenAL channels; no screenshot or human listening for this assertion.'}
        write(directory / 'independent-audio-review.json', report)
        client_reviews.append(report)
        if result.get('success') is True and not passed:
            problems.append(case + '/' + role + ' claims success without complete native audio/context/capture evidence')
    expected_result = 'FLED' if case == 'wild-flee' else 'FORFEIT'
    verified = (bool(client_reviews) and all(item['success'] for item in client_reviews)
                and ended.get('endResult') == expected_result and ended.get('ended') is True
                and identities.get('success') is True and identities.get('admin_stop_used') is False
                and identities.get('direct_battle_state_mutation') is False
                and ended.get('isPvW' if case == 'wild-flee' else 'isPvN' if case == 'trainer-forfeit' else 'isPvP') is True)
    if TRAINER:
        invoked = get(case_dir / 'server/trainer-binding-invoked.json')
        registered_server = get(case_dir / 'server/trainer-binding-registration.json')
        registered_client = get(case_dir / 'primary/trainer-binding-registration.json')
        verified = (verified and registered_server.get('success') is True and registered_client.get('success') is True
                    and invoked.get('success') is True and invoked.get('invocations') == 1
                    and invoked.get('nativeNpcInteraction') is True and invoked.get('nativeClientPacketDispatch') is True
                    and invoked.get('battleId') == begun.get('battleId') == ended.get('battleId')
                    and {actor['type'] for actor in begun.get('nativeActors', [])} == {'PLAYER', 'NPC'})
    case_reviews.append({'case': case, 'success': verified, 'end_result': ended.get('endResult'),
                         'clients': client_reviews, 'server_timing': get(case_dir / 'server/server-timing.json')})

trainer = get(NATIVE / ('trainer-binding.json' if TRAINER else 'trainer-capability.json'))
if summary.get('success') is True:
    if not all(item['success'] for item in case_reviews):
        problems.append('Batch claims success without every supported native case verified')
    if (summary.get('source_commit') != SOURCE or summary.get('harness_commit') != COMMIT
            or str(summary.get('run_id')) != RUN or summary.get('packaged_jar_sha256') != JAR_SHA
            or summary.get('private_recordings_used') is not False):
        problems.append('Successful batch provenance/private-audio scope differs')
    if TRAINER:
        if trainer.get('verified') is not True or trainer.get('jar_sha256') != JAR_SHA or trainer.get('harness_commit') != COMMIT:
            problems.append('Supported trainer NPC binding verification or provenance is missing')
    elif trainer.get('supported_by_existing_fixture') is not False:
        problems.append('Missing explicit trainer eligibility scope')

forbidden = {'.mp3', '.ogg', '.wav', '.flac', '.m4a', '.zip', '.7z', '.rar', '.exe', '.dll', '.so',
             '.dylib', '.bat', '.ps1', '.class', '.dat', '.mca', '.mcr'}
secret_patterns = [re.compile(r'\bgh[pousr]_[A-Za-z0-9]{30,}\b'), re.compile(r'\bgithub_pat_[A-Za-z0-9_]{30,}\b'),
                   re.compile(r'\bAKIA[A-Z0-9]{16}\b'), re.compile(r'-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----')]
privacy_problems = []
checked = 0
for directory in (OUT, ROOT / 'build/libs', ROOT / 'build/reports', ROOT / 'build/test-results'):
    for path in directory.rglob('*'):
        if path.is_symlink():
            privacy_problems.append('Linked evidence: ' + str(path.relative_to(ROOT)))
        if not path.is_file():
            continue
        checked += 1
        if path.suffix.lower() in forbidden or path.suffix.lower() == '.jar' and (path != jar or not jar_verified):
            privacy_problems.append('Unexpected audio/archive/executable/world file: ' + str(path.relative_to(ROOT)))
        if path.suffix.lower() in {'.json', '.jsonl', '.log', '.txt', '.xml', '.md', '.html', '.js'}:
            content = path.read_text(errors='replace')
            if any(pattern.search(content) for pattern in secret_patterns):
                privacy_problems.append('Possible credential material: ' + str(path.relative_to(ROOT)))
problems += privacy_problems
if os.environ.get('GITHUB_OUTPUT'):
    with open(os.environ['GITHUB_OUTPUT'], 'a') as output:
        output.write('upload_safe=' + ('false' if privacy_problems else 'true') + '\n')

index = {
    'artifact_name': ARTIFACT, 'source_commit': SOURCE, 'harness_commit': COMMIT, 'run_id': RUN,
    'run_attempt': ATTEMPT, 'run_url': RUN_URL,
    'tested_jar': {'file': 'build/libs/' + JAR_NAME, 'sha256': JAR_SHA, 'bytes': JAR_BYTES,
                   'source_commit': SOURCE, 'rebuilt_in_this_run': False},
    'runtime_success': summary.get('success') is True and all(item['success'] for item in case_reviews) and not problems,
    'native_cases': case_reviews, 'trainer_scope': trainer,
    'new_capture_count': sum(entry['status'] == 'captured' and not entry['reused_from_prior_run'] for entry in captures),
    'reused_capture_count': sum(entry['status'] == 'captured' and entry['reused_from_prior_run'] for entry in captures),
    'captures': captures, 'focused_tests_reused': 5, 'focused_tests_run_id': '46833256843',
    'historical_beta2_tests_reused': 78, 'wild_victory_reused_from_run': '46834333650', 'wild_and_pvp_reused_from_run': BASELINE_RUN if TRAINER else None,
    'runtime_result': 'build/ci/battle-cases/all-results.json', 'dependencies': summary.get('dependencies', []),
    'privacy_scope_files_checked': checked, 'upload_scope_safe': not privacy_problems, 'problems': problems,
    'headless_checks': [
        {'scenario': 'Native registry/end result and independent source/channel review', 'screenshot': None,
         'evidence': 'battle-cases/<case>/<role>/independent-audio-review.json and server/server-battle-ended.json',
         'scope': 'No screenshot; context screenshots are separate and cannot prove audible playback or exclusivity.'},
        {'scenario': 'Supported NPC API binding and native packet dispatch' if TRAINER else 'Exact dependency trainer eligibility',
         'screenshot': None, 'evidence': 'battle-cases/trainer-binding.json' if TRAINER else 'battle-cases/trainer-capability.json',
         'scope': 'No screenshot; API registration, native interaction stack and server battle identity are nonvisual records.' if TRAINER else 'No screenshot; source/binary inspection is not a trainer battle pass.'},
        {'scenario': 'Exact JAR hashes, retained originals and five completed candidate tests', 'screenshot': None,
         'evidence': ('reused-trainer.json' if TRAINER else 'reused-native-cases.json') + ', archive-audit.json and retained test reports',
         'scope': 'No screenshot; previous results retain their original test runs and were not rerun.'},
    ],
    'historical_visual_limits': reused.get('historical_visual_limits', []),
    'limitations': summary.get('limitations', ['Incomplete runtime; inspect original per-case results/logs.']),
}
write(OUT / 'evidence-index.json', index)
lines = ['# CRMP beta.3 native exit evidence', '',
         f'- Artifact: `{ARTIFACT}`', f'- Actual run: [{RUN}, attempt {ATTEMPT}]({RUN_URL})',
         f'- Exact JAR: `{JAR_NAME}` ({JAR_BYTES} bytes)', f'- SHA-256: `{JAR_SHA}`',
         f'- Product commit: `{SOURCE}`', f'- Separate harness commit: `{COMMIT}`',
         f'- Supported native cases verified: `{index["runtime_success"]}`', '',
         'The candidate was reused unchanged. Completed wild victory/flee, PvP (when retained), title/default/reload and focused tests were not rerun. Every new client/server loads the exact packaged candidate; only the separate observer/input driver and explicitly selected fixture binding are compiled here.', '',
         '## Native cases', '', '| Case | Verified | Native result | Actual clients |', '|---|---|---|---|']
for review in case_reviews:
    lines.append(f'| {review["case"]} | {review["success"]} | {review["end_result"]} | ' + ', '.join(r['role'] for r in review['clients']) + ' |')
lines += ['', ('The newly authorized trainer fixture uses [supported exact-version NPC API binding evidence](battle-cases/trainer-binding.json). Normal right-click packet dispatch starts a native player/NPC battle; native Forfeit ends it. The binding is separate from the unchanged production JAR.' if TRAINER else 'Trainer is **not exercised**: see [exact fixture eligibility](battle-cases/trainer-capability.json). No trainer addon/API adapter is substituted. A missing trainer battle is not an audio pass.'), '',
          '## New original screenshots', '', '| Scenario | Original PNG | Paired result |', '|---|---|---|']
for entry in captures:
    if entry['reused_from_prior_run']:
        continue
    shot = '[PNG](' + entry['screenshot_path'].removeprefix('build/ci/') + ')' if entry['status'] == 'captured' else '**No screenshot**'
    result = '[JSON](' + entry['result'].removeprefix('build/ci/') + ')' if entry['result'] else 'Not reached'
    lines.append('| ' + entry['checkpoint'] + ' | ' + shot + ' | ' + result + ' |')
lines += ['', 'Original framebuffers show real UI/world context. Independent channel reviews establish no-overlap/current-track assertions; OpenAL uses a null output device and no human heard these runs.', '',
          '## Retained originals', '',
          f'All {BASELINE_CAPTURES} previous captures retain their original run/source/hash, including historical failures and limited early frames. See [original evidence]({reused.get("preserved_directory", "").removeprefix("build/ci/")}/build/ci/EVIDENCE.md) and the relocated paths in this run\'s `evidence-index.json`.', '',
          '## Nonvisual evidence', '']
for item in index['headless_checks']:
    lines.append('- **' + item['scenario'] + ': no screenshot.** ' + item['scope'] + ' Evidence: `' + item['evidence'] + '`.')
lines += ['', '## Scope and remaining gaps', ''] + ['- ' + note for note in index['limitations']]
lines += ['- Preserved visual limitation: ' + note for note in index['historical_visual_limits']]
if problems:
    lines += ['', '## Evidence problems', ''] + ['- ' + issue for issue in problems]
if not index['runtime_success']:
    lines += ['', 'The supported native-case batch is incomplete. Missing or failed checkpoints are not passes; inspect the labelled results, logs and original failure captures.']
(OUT / 'EVIDENCE.md').write_text('\n'.join(lines) + '\n')
if os.environ.get('GITHUB_STEP_SUMMARY'):
    with open(os.environ['GITHUB_STEP_SUMMARY'], 'a') as output:
        output.write(f'\n## Native exits on exact beta.3\n\nArtifact `{ARTIFACT}`; supported cases verified: `{index["runtime_success"]}`. '
                     f'Original new captures: {index["new_capture_count"]}; preserved: {index["reused_capture_count"]}. '
                     + ('Supported trainer binding and retained visual limits are explicit; see `build/ci/EVIDENCE.md`.\n' if TRAINER else 'Trainer eligibility gap is explicit; see `build/ci/EVIDENCE.md`.\n'))
if problems:
    raise SystemExit('\n'.join(problems))
