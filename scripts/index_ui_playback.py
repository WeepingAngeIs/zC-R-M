"""Review raw native channels and index original UI/playback context captures."""
import os
import re
import struct
from ui_playback_common import *

require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('CRMP_UI_PLAYBACK') == 'true', 'Hosted playback evidence only')
OUT = ROOT / 'build/ci'
UI = OUT / 'ui-playback'
CLIENT = UI / 'client'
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
    require(raw[:8] == b'\x89PNG\r\n\x1a\n' and raw[12:16] == b'IHDR', 'Invalid original PNG')
    require(list(struct.unpack('>II', raw[16:24])) == [shot['width'], shot['height']], 'Original dimensions changed')
    require(digest(path) == shot['sha256'], 'Original image bytes changed')


def identity(record):
    runtime = record.get('packagedRuntime', {})
    require(record.get('sourceCommit') == SOURCE and record.get('harnessCommit') == COMMIT
            and str(record.get('runId')) == RUN and str(record.get('runAttempt')) == ATTEMPT
            and runtime.get('jarSha256') == JAR_SHA and runtime.get('jarBytes') == JAR_BYTES
            and runtime.get('productCommit') == SOURCE, 'Wrong exact-candidate observation identity')


def review_audio(data, finished):
    identity(data)
    require(data.get('success') is True and not data.get('error'), 'Audio observer did not complete')
    events, samples = data['events'], data['samples']
    require(len(samples) == data['channelSamples'] and len(samples) >= 200, 'Incomplete bounded channel trace')
    armed, choice, first, returned = (data[k] for k in ('armedTick', 'choiceTick', 'firstChosenTick', 'returnTick'))
    require(0 <= armed < choice <= first <= returned < finished['tick'] and first - choice <= 100,
            'Invalid selection/handoff timeline')
    clicks = [e for e in events if e['kind'] == 'native-choice-requested']
    returns = [e for e in events if e['kind'] == 'native-return-to-gameplay']
    require(len(clicks) == len(returns) == 1 and clicks[0]['tick'] == choice and returns[0]['tick'] == returned,
            'Expected one native choice and gameplay return')
    starts = [e for e in events if e['kind'] in ('PlayStreamingSourceEvent', 'PlaySoundSourceEvent')]
    after = [e for e in starts if e.get('choiceTick', -1) >= 0 and e.get('role') == 'ambient']
    require(after and after[0]['sound'] == 'crmp:explore' and after[0]['tick'] == first,
            'First actual source after the choice is wrong')
    overlapping = [s for s in samples if len(s['playing']) > 1]
    vanilla = [s for s in samples if s['ownsMusic'] and any(p['role'] == 'vanilla' for p in s['playing'])]
    stale = [s for s in samples if s['choiceTick'] >= 0 and (s['firstChosenTick'] >= 0 or s['tick'] - choice > 100)
             and any(p['sound'] != 'crmp:explore' for p in s['playing'])]
    wrong_sources = [e for e in after if e['sound'] != 'crmp:explore']
    stale_requests = [e for e in events if e['kind'] == 'PlaySoundEvent' and e.get('choiceTick', -1) >= 0
                      and not e.get('cancelled') and e['sound'] == 'crmp_local:pewter']
    menu_restarts = [e for e in starts if e['tick'] >= armed and e['role'] == 'menu']
    baseline = [s for s in samples if s['armedTick'] >= 0 and s['choiceTick'] < 0
                and len(s['playing']) == 1 and s['playing'][0]['sound'] == 'crmp_local:pewter']
    chosen = [s for s in samples if s['choiceTick'] >= 0 and any(p['sound'] == 'crmp:explore' for p in s['playing'])]
    returned_playing = [s for s in samples if s['returnTick'] >= 0 and s['inWorld'] and s['cause'] == 'client-tick'
                        and len(s['playing']) == 1 and s['playing'][0]['sound'] == 'crmp:explore']
    require(not (overlapping or vanilla or stale or wrong_sources or stale_requests or menu_restarts),
            'Raw channel/source trace contains overlap, stale or unexpected playback')
    require(len(baseline) == data['baselinePlayingSamples'] and len(baseline) >= 40
            and len(chosen) == data['chosenPlayingSamples'] and len(chosen) >= 25
            and len(returned_playing) == data['returnedPlayingSamples'] and len(returned_playing) >= 120
            and data['returnedGameplayTicks'] >= 200 and finished['tick'] - returned >= 200,
            'Insufficient real baseline/selected/gameplay channel coverage')
    require(all(data.get(k) == 0 for k in ('overlapSamples', 'vanillaAfterOwnership', 'staleRequests', 'staleSourceEvents',
                                         'stalePlayingSamples', 'wrongSourceEvents', 'menuRestarts')), 'Observer counters disagree')
    for sample in samples:
        for item in sample['playing']:
            require(item['state'] == 'playing' and item['gain'] > .000001 and isinstance(item['source'], int),
                    'Playing record is not an actual nonzero-gain AL source')
    return {'success': True, 'baseline_sound': 'crmp_local:pewter', 'first_chosen_sound': after[0]['sound'],
            'choice_tick': choice, 'first_chosen_tick': first, 'start_latency_client_ticks': first - choice,
            'return_tick': returned, 'returned_gameplay_ticks': data['returnedGameplayTicks'],
            'baseline_playing_samples': len(baseline), 'chosen_playing_samples': len(chosen),
            'returned_playing_samples': len(returned_playing), 'channel_samples': len(samples),
            'overlap_samples': len(overlapping), 'stale_playing_samples': len(stale), 'wrong_source_events': len(wrong_sources),
            'stale_requests': len(stale_requests), 'vanilla_after_ownership': len(vanilla), 'menu_restarts': len(menu_restarts),
            'source_commit': SOURCE, 'harness_commit': COMMIT, 'run_id': RUN, 'jar_sha256': JAR_SHA,
            'screenshot': None, 'scope': 'Independent review of actual source events and OpenAL channels/gains; no human listening or screenshot proof of audio.'}


OUT.mkdir(parents=True, exist_ok=True)
jar_verified = False
try:
    tested = candidate(); jar_verified = True
except Exception as error:
    tested = {}; problems.append(str(error))
jar = ROOT / 'build/libs' / JAR_NAME
reused = get(OUT / 'reused-ui-playback.json')
summary = get(UI / 'runtime-result.json')
finished = get(CLIENT / 'finished.json')
server = get(UI / 'server/server-finished.json')
audio = get(CLIENT / 'sound-observations.json')
if not (reused.get('success') is True and reused.get('run_id') == BASE_RUN and reused.get('jar_sha256') == JAR_SHA
        and reused.get('original_captures_preserved') == 83 and reused.get('exact_candidate_reused') is True):
    problems.append('Missing exact beta.5 and original evidence retention gate')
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
for name in list(CHECKPOINTS) + (['failure'] if (CLIENT / 'failure.json').exists() else []):
    path = CLIENT / (name + '.json')
    record = get(path)
    item = {'checkpoint': 'ui-playback/' + name, 'result': str(path.relative_to(ROOT)) if path.exists() else None,
            'status': 'no screenshot', 'reason': 'Checkpoint not reached', 'reused_from_prior_run': False}
    shot = record.get('screenshot')
    if shot:
        try:
            identity(record)
            expected_path = str((CLIENT / 'screenshots' / (name + '.png')).relative_to(ROOT))
            require(shot['path'] == expected_path, 'Wrong original image path')
            png(ROOT / safe_relative(expected_path), shot)
            if name != 'failure':
                screen = 'in_world' if name in ('normal-world', 'playback-return') else 'dev.anya.crmp.client.PresetScreen'
                require([shot['width'], shot['height']] == [1280, 720] and [shot['guiWidth'], shot['guiHeight']] == [640, 360]
                        and shot['screen'] == screen and shot.get('completedRenderFramesWaited', 0) >= 3, 'Wrong rendered checkpoint context')
                require(record.get('dimension') == 'minecraft:overworld' and record.get('biome') == 'minecraft:plains'
                        and record.get('dayTime', -1) % 24000 == 6000, 'Not ordinary daytime plains music context')
                if name in ('normal-selected', 'playback-return'):
                    require(record.get('selectedPreset') == record.get('resolvedPreset') == 'standalone'
                            and record.get('sound') == 'crmp:explore' and record.get('voicePlaying') is True,
                            'Chosen preset/voice not observed at checkpoint')
            item.update(status='captured', reason=None, screenshot=shot, screenshot_path=expected_path,
                        source_commit=SOURCE, harness_commit=COMMIT, run_id=RUN, run_attempt=ATTEMPT,
                        run_url=RUN_URL, packaged_jar_sha256=JAR_SHA,
                        scope='Unmodified actual UI/world framebuffer; the separate raw trace establishes audio state.')
        except Exception as error:
            item.update(status='invalid screenshot', reason=str(error)); problems.append(name + ': ' + str(error))
    captures.append(item)
new_count = sum(c['status'] == 'captured' and not c['reused_from_prior_run'] for c in captures)
review = {'success': False, 'screenshot': None}
try:
    identity(finished)
    require(summary.get('success') is True and finished.get('success') is True and server.get('success') is True
            and new_count == 4 and finished.get('screen') == 'in_world' and finished.get('mp3Failures') == 0,
            'Exact packaged runtime or original captures incomplete')
    require(finished.get('selectedPreset') == finished.get('resolvedPreset') == 'standalone'
            and finished.get('sound') == 'crmp:explore' and finished.get('voicePlaying') is True,
            'Gameplay does not reflect the native choice')
    inputs = finished.get('inputs', [])
    clicks = [i for i in inputs if i['type'] == 'native screen mouse press/release' and i['handled']]
    require(sum(i['value'] == 'Standalone fallback' for i in clicks) == 1
            and sum(i['value'] == 'Done' for i in clicks) == 1
            and any('config' in i['value'].lower() for i in clicks)
            and any(i['type'] == 'native KeyboardHandler' for i in inputs)
            and any(i['type'] == 'return to world' and i['screenAfter'] == 'in_world' for i in inputs),
            'One native entry, selection and return were not recorded')
    review = review_audio(audio, finished)
except Exception as error:
    review['error'] = str(error); problems.append(str(error))
write(UI / 'independent-review.json', review)
if server and (server.get('sourceCommit') != SOURCE or str(server.get('runId')) != RUN or server.get('jarSha256') != JAR_SHA):
    problems.append('Wrong exact dedicated-server record identity')

forbidden = {'.mp3', '.ogg', '.wav', '.flac', '.m4a', '.zip', '.7z', '.rar', '.exe', '.dll', '.so', '.dylib',
             '.bat', '.ps1', '.class', '.mca', '.mcr', '.dat', '.dat_old'}
secrets = [re.compile(r'gh[pousr]_[A-Za-z0-9]{20,}'), re.compile(r'github_pat_[A-Za-z0-9_]{20,}'),
           re.compile(r'-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----'), re.compile(r'\bAKIA[A-Z0-9]{16}\b'),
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
         'ui_playback': review, 'ui_matrix_reused_from_run': BASE_RUN, 'portal_reused_from_run': '46934607152',
         'trainer_reused_from_run': '46867473084', 'wild_and_pvp_reused_from_run': '46850547033',
         'dependencies': summary.get('dependencies', []), 'server_timing': server,
         'production_rebuilt': False, 'candidate_unit_tests_executed_this_run': 0,
         'privacy_scope_files_checked': checked, 'upload_scope_safe': not privacy, 'problems': problems,
         'historical_visual_limits': reused.get('historical_visual_limits', []),
         'limitations': summary.get('limitations', ['Runtime incomplete; no passing playback claim.']),
         'headless_checks': [{'scenario': 'Actual playback, overlap and stale-source checks', 'screenshot': None,
                              'evidence': 'ui-playback/client/sound-observations.json, ui-playback/independent-review.json'},
                             {'scenario': 'Exact candidate, approved dependencies and prior original bytes', 'screenshot': None,
                              'evidence': 'archive-audit.json, ui-playback/dependencies.json, reused-ui-playback.json'}]}
write(OUT / 'evidence-index.json', index)
lines = ['# Exact beta.5 native UI choice and playback handoff', '', f'- Run: [{RUN}, attempt {ATTEMPT}]({RUN_URL})',
         f'- Artifact: `{ARTIFACT}`', f'- Product: `{SOURCE}`; observer harness: `{COMMIT}`',
         f'- Unchanged candidate: `{JAR_NAME}`, {JAR_BYTES} bytes, SHA-256 `{JAR_SHA}`',
         '- Runtime verified: `' + str(index['runtime_success']) + '`', '',
         'One native Escape → Mods → search → CRMP → Config entry, one Standalone fallback click, then Done/Escape return to gameplay. Only observer/driver classes were compiled; the production JAR was reused unchanged. All audio is original CC0, with no private recordings.', '',
         '## Original screenshots', '', '| Scenario | Original PNG | Paired record |', '|---|---|---|']
for c in captures:
    if c['reused_from_prior_run']: continue
    image = '[PNG](' + c['screenshot_path'].removeprefix('build/ci/') + ')' if c['status'] == 'captured' else '**No screenshot**'
    record = '[JSON](' + c['result'].removeprefix('build/ci/') + ')' if c['result'] else 'Not reached'
    lines.append('| ' + c['checkpoint'] + ' | ' + image + ' | ' + record + ' |')
lines += ['', 'All images are unchanged framebuffers after three completed render frames. Images show UI/world context only.', '',
          '## Playback and retained evidence', '',
          '- [Raw source/channel observations](ui-playback/client/sound-observations.json) and [independent review](ui-playback/independent-review.json) have **no screenshot**. OpenAL null output is not human listening.',
          '- All 83 previous originals and their raw records are retained byte-for-byte. The normal/compact beta.5 UI matrix, beta.4 portal pass and beta.3 trainer/wild/PvP passes keep their original scopes; none were rerun.',
          '- [Exact original audit](archive-audit.json), [retained file hashes](reused-ui-playback.json) and short disposable-server timing have **no screenshot**.', '', '## Limits', '']
lines += ['- ' + item for item in index['limitations'] + index['historical_visual_limits']]
if problems: lines += ['', '## Problems', ''] + ['- ' + item for item in problems]
(OUT / 'EVIDENCE.md').write_text('\n'.join(lines) + '\n')
if os.environ.get('GITHUB_STEP_SUMMARY'):
    with open(os.environ['GITHUB_STEP_SUMMARY'], 'a') as output:
        output.write(f'\n## One native UI playback choice on exact beta.5\n\nRun {RUN}; product `{SOURCE}`; harness `{COMMIT}`. '
                     f'Passed: {not problems}. {new_count} new and {index["reused_capture_count"]} retained original PNGs. '
                     'Actual audio assertions are in the raw channel trace and independent review, not the screenshots.\n')
if problems:
    raise SystemExit('UI playback evidence incomplete: ' + '; '.join(problems))
