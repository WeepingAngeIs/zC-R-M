"""Review actual disconnect/rejoin sources and retain every original rendered frame."""
import os
import re
import struct
from rejoin_common import *

require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('CRMP_REJOIN_ONLY') == 'true', 'Hosted disconnect/rejoin evidence only')
OUT = ROOT / 'build/ci'
UI = OUT / 'rejoin'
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
    require(len(samples) == data['channelSamples'] and len(samples) >= 200, 'Incomplete channel trace')
    armed, disconnect, logout, absent, rejoin, login, resumed = (data[k] for k in
        ('armedTick', 'disconnectTick', 'logoutTick', 'worldAbsentTick', 'rejoinTick', 'secondLoginTick', 'firstResumedTick'))
    require(0 <= armed < disconnect <= logout <= absent < rejoin <= login <= resumed < finished['tick'], 'Invalid native lifecycle timeline')
    require(100 <= finished['tick'] - resumed < 150, 'Exactly-once observation must finish before the eight-second tone naturally ends')
    native_disconnect = [e for e in events if e['kind'] == 'native-disconnect']
    native_rejoin = [e for e in events if e['kind'] == 'native-rejoin']
    logins = [e for e in events if e['kind'] == 'client-logging-in']
    logouts = [e for e in events if e['kind'] == 'client-logging-out']
    cleanups = [e for e in events if e['kind'] == 'empty-session-cleanup']
    require(all(e['session'] == 0 and not e['hasWorld'] and not e['hasPlayer'] and not e['hasConnection'] for e in cleanups),
            'A live session was incorrectly excluded as an empty cleanup')
    require(len(native_disconnect) == len(native_rejoin) == len(logouts) == 1 and len(logins) == 2
            and data['logins'] == 2 and data['logoutsBeforeCompletion'] == 1
            and [e['session'] for e in logins] == [1, 2]
            and native_disconnect[0]['tick'] == disconnect and native_rejoin[0]['tick'] == rejoin,
            'Not exactly one real native disconnect/rejoin')
    old_playing = native_disconnect[0]['oldPlaying']
    require(len(old_playing) == 1 and old_playing[0]['sound'] == 'crmp_local:pewter'
            and old_playing[0]['session'] == 1, 'No actual old-world voice at Disconnect')
    old_serial = old_playing[0]['ownerSerial']
    starts = [e for e in events if e['kind'] in ('PlayStreamingSourceEvent', 'PlaySoundSourceEvent')]
    new_sources = [e for e in starts if e['role'] == 'ambient' and e['session'] == 2]
    require(len(new_sources) == data['resumedSourceEvents'] == 1
            and new_sources[0]['sound'] == 'crmp_local:pewter' and new_sources[0]['tick'] == resumed
            and new_sources[0]['ownerSerial'] != old_serial, 'Not exactly one fresh intended source after rejoin')
    wrong_sources = [e for e in starts if e['role'] == 'ambient' and
                     (e['sound'] != 'crmp_local:pewter' or e['session'] == 0 or e['session'] == 1 and e.get('releaseBoundary'))]
    overlaps = [s for s in samples if len(s['playing']) > 1]
    duplicates = [s for s in samples if len(s['playing']) + len(s['zeroGainPlaying']) > 1]
    active = lambda s: [p for p in s['observedOwners'] if p['state'] in ('playing', 'paused')]
    vanilla = [s for s in samples if s['ownsMusic'] and any(p['role'] == 'vanilla' for p in active(s))]
    stale = [s for s in samples if
             (s['releaseBoundary'] and any(p['role'] == 'ambient' and p['session'] == 1 for p in active(s)))
             or (s['resumedTick'] >= 0 and any(p['sound'] != 'crmp_local:pewter' or p['session'] != 2 for p in active(s)))]
    barriers = [s for s in samples if s['cause'] == 'logout-barrier']
    require(len(barriers) == 1 and barriers[0]['logoutTick'] == logout and barriers[0]['releaseBoundary']
            and not any(p['role'] == 'ambient' for p in active(barriers[0])), 'Old-world voice not released at audio-executor logout barrier')
    only = lambda s, epoch: len(s['playing']) == 1 and s['playing'][0]['sound'] == 'crmp_local:pewter' and s['playing'][0]['session'] == epoch
    baseline = [s for s in samples if s['armedTick'] >= 0 and s['disconnectTick'] < 0 and only(s, 1)]
    offline = [s for s in samples if s['releaseBoundary'] and s['worldAbsentTick'] >= 0 and s['rejoinTick'] < 0 and not s['hasWorld']]
    resumed_playing = [s for s in samples if s['resumedTick'] >= 0 and only(s, 2)]
    gameplay = [s for s in resumed_playing if s['gameplay'] and s['cause'] == 'client-tick']
    require(not (wrong_sources or overlaps or duplicates or vanilla or stale), 'Raw source/channel trace contains stale, duplicate, vanilla or wrong music')
    require(all(not any(p['role'] != 'menu' for p in active(s)) for s in offline), 'World/vanilla music persisted while disconnected')
    require(len(baseline) == data['baselinePlayingSamples'] and len(baseline) >= 40
            and len(offline) == data['disconnectedSamples'] and len(offline) >= 40
            and len(resumed_playing) == data['resumedPlayingSamples'] and len(gameplay) == data['resumedGameplayPlayingSamples']
            and len(gameplay) >= 80, 'Insufficient or inconsistent actual baseline/release/resume coverage')
    require(all(data.get(k) == 0 for k in ('overlapSamples', 'duplicateChannels', 'vanillaAfterOwnership', 'staleOwnerSamples', 'wrongSourceEvents')),
            'Observer counters disagree with raw review')
    for sample in samples:
        for item in sample['playing']:
            require(item['state'] == 'playing' and item['gain'] > .000001 and isinstance(item['source'], int)
                    and isinstance(item['ownerSerial'], int), 'Not an actual nonzero-gain AL source')
    return {'success': True, 'expected_sound': 'crmp_local:pewter', 'old_owner_serial': old_serial,
            'new_owner_serial': new_sources[0]['ownerSerial'], 'new_source_id': new_sources[0]['source'],
            'disconnect_tick': disconnect, 'logout_tick': logout, 'logout_barrier_tick': barriers[0]['tick'],
            'world_absent_tick': absent, 'rejoin_tick': rejoin, 'second_login_tick': login, 'first_resumed_tick': resumed,
            'resume_latency_after_login_client_ticks': resumed - login,
            'post_resume_client_ticks': finished['tick'] - resumed, 'resumed_source_events': len(new_sources),
            'empty_session_cleanup_events': cleanups,
            'baseline_playing_samples': len(baseline), 'disconnected_samples': len(offline),
            'resumed_playing_samples': len(resumed_playing), 'resumed_gameplay_playing_samples': len(gameplay),
            'channel_samples': len(samples), 'overlap_samples': len(overlaps), 'duplicate_channels': len(duplicates),
            'stale_owner_samples': len(stale), 'wrong_source_events': len(wrong_sources), 'vanilla_after_ownership': len(vanilla),
            'source_commit': SOURCE, 'harness_commit': COMMIT, 'run_id': RUN, 'jar_sha256': JAR_SHA,
            'screenshot': None, 'scope': 'Independent raw source identity and OpenAL state/gain review; one resume before natural fixture completion, no human listening or screenshot proof of audio.'}


OUT.mkdir(parents=True, exist_ok=True)
jar_verified = False
try:
    tested = candidate(); jar_verified = True
except Exception as error:
    tested = {}; problems.append(str(error))
jar = ROOT / 'build/libs' / JAR_NAME
reused = get(OUT / 'reused-rejoin.json')
summary = get(UI / 'runtime-result.json')
finished = get(CLIENT / 'finished.json')
server = get(UI / 'server/server-finished.json')
audio = get(CLIENT / 'sound-observations.json')
if not (reused.get('success') is True and reused.get('run_id') == INPUT_RUN and reused.get('prior_completed_run') == BASE_RUN
        and reused.get('jar_sha256') == JAR_SHA and reused.get('original_captures_preserved') == 88 and reused.get('exact_candidate_reused') is True):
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
    item = {'checkpoint': 'rejoin/' + name, 'result': str(path.relative_to(ROOT)) if path.exists() else None,
            'status': 'no screenshot', 'reason': 'Checkpoint not reached', 'reused_from_prior_run': False}
    shot = record.get('screenshot')
    if shot:
        try:
            identity(record)
            expected_path = str((CLIENT / 'screenshots' / (name + '.png')).relative_to(ROOT))
            require(shot['path'] == expected_path, 'Wrong original image path')
            png(ROOT / safe_relative(expected_path), shot)
            if name != 'failure':
                screens = {'before-disconnect': 'in_world', 'after-rejoin': 'in_world',
                           'disconnect-control': '.PauseScreen', 'disconnected': '.JoinMultiplayerScreen',
                           'rejoin-control': '.DirectJoinServerScreen'}
                require([shot['width'], shot['height']] == [1280, 720] and [shot['guiWidth'], shot['guiHeight']] == [640, 360]
                        and shot['screen'].endswith(screens[name]) and shot.get('completedRenderFramesWaited', 0) >= 3, 'Wrong rendered checkpoint context')
                if name in ('before-disconnect', 'disconnect-control', 'after-rejoin'):
                    require(record.get('dimension') == 'minecraft:overworld' and record.get('biome') == 'minecraft:plains'
                            and record.get('dayTime', -1) % 24000 == 6000
                            and record.get('selectedPreset') == 'auto' and record.get('resolvedPreset') == 'unyielding'
                            and record.get('sound') == 'crmp_local:pewter' and record.get('voicePlaying') is True,
                            'Wrong same-biome intended preset context')
                else:
                    require(record.get('hasWorld') is False and record.get('hasConnection') is False, 'Not actually disconnected')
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
            and new_count == 5 and finished.get('screen') == 'in_world' and finished.get('mp3Failures') == 0,
            'Exact packaged runtime or original captures incomplete')
    require(finished.get('selectedPreset') == 'auto' and finished.get('resolvedPreset') == 'unyielding'
            and finished.get('sound') == 'crmp_local:pewter' and finished.get('voicePlaying') is True
            and finished.get('newClientWorld') is True and finished.get('newConnection') is True,
            'Real rejoin has not resumed the intended preset')
    before = get(CLIENT / 'before-disconnect.json')
    require(finished.get('localPackSha256') == before.get('localPackSha256')
            and finished.get('localPackSha256') == get(UI / 'fixture-provenance.json').get('legacy_fixture_sha256')
            and finished.get('mp3PlaybackPcmBytes', 0) > before.get('mp3PlaybackPcmBytes', 0), 'Synthetic pack identity or fresh decoded playback missing')
    inputs = finished.get('inputs', [])
    clicks = [i for i in inputs if i['type'] == 'native screen mouse press/release' and i['handled']]
    require(sum(i['value'] == 'Disconnect' for i in clicks) == 1
            and sum(i['value'] == 'Direct Connection' for i in clicks) == 1
            and sum(i['value'] == 'Join Server' for i in clicks) == 1
            and sum(i['type'] == 'native address typing' and i['value'] == '127.0.0.1:25565' for i in inputs) == 1
            and sum(i['type'] == 'native KeyboardHandler' for i in inputs) == 1, 'One native disconnect/rejoin path was not recorded')
    authoritative = get(UI / 'server/rejoined.json')
    ready = get(UI / 'server/server-ready.json')
    require(authoritative.get('success') is True and authoritative.get('serverStarts') == ready.get('serverStarts') == server.get('serverStarts') == 1
            and authoritative.get('serverBootId') == ready.get('serverBootId') == server.get('serverBootId')
            and authoritative.get('jarSha256') == JAR_SHA and str(authoritative.get('runId')) == RUN
            and [e['kind'] for e in authoritative.get('events', [])] == ['login', 'logout', 'login'], 'Dedicated server did not witness one normal rejoin without restart')
    require(all(e['player'] == 'CRMPBattle' and e['dimension'] == 'minecraft:overworld' and e['biome'] == 'minecraft:plains'
                and e['dayTime'] % 24000 == 6000 for e in authoritative['events']), 'Authoritative same-biome/server context differs')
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
         'disconnect_rejoin': review, 'default_and_ui_playback_reused_from_run': BASE_RUN, 'portal_reused_from_run': '46934607152',
         'trainer_reused_from_run': '46867473084', 'wild_and_pvp_reused_from_run': '46850547033',
         'dependencies': summary.get('dependencies', []), 'server_timing': server,
         'production_rebuilt': False, 'candidate_unit_tests_executed_this_run': 0,
         'privacy_scope_files_checked': checked, 'upload_scope_safe': not privacy, 'problems': problems,
         'historical_visual_limits': reused.get('historical_visual_limits', []),
         'limitations': summary.get('limitations', ['Runtime incomplete; no passing playback claim.']),
         'headless_checks': [{'scenario': 'Actual old-voice release, exactly-once resume, overlap and stale-source checks', 'screenshot': None,
                              'evidence': 'rejoin/client/sound-observations.json, rejoin/independent-review.json'},
                             {'scenario': 'Exact candidate, approved dependencies and prior original bytes', 'screenshot': None,
                              'evidence': 'archive-audit.json, rejoin/dependencies.json, reused-rejoin.json'}]}
write(OUT / 'evidence-index.json', index)
lines = ['# Exact beta.5 native Disconnect and same-server rejoin', '', f'- Run: [{RUN}, attempt {ATTEMPT}]({RUN_URL})',
         f'- Artifact: `{ARTIFACT}`', f'- Product: `{SOURCE}`; observer harness: `{COMMIT}`',
         f'- Unchanged candidate: `{JAR_NAME}`, {JAR_BYTES} bytes, SHA-256 `{JAR_SHA}`',
         '- Runtime verified: `' + str(index['runtime_success']) + '`', '',
         'One native Escape → Disconnect, then Direct Connection → same loopback address → Join Server, returning to the same daytime plains on the same running server. Only observer/driver classes were compiled; the production JAR was reused unchanged. All audio is original CC0, with no private recordings.', '',
         '## Original screenshots', '', '| Scenario | Original PNG | Paired record |', '|---|---|---|']
for c in captures:
    if c['reused_from_prior_run']: continue
    image = '[PNG](' + c['screenshot_path'].removeprefix('build/ci/') + ')' if c['status'] == 'captured' else '**No screenshot**'
    record = '[JSON](' + c['result'].removeprefix('build/ci/') + ')' if c['result'] else 'Not reached'
    lines.append('| ' + c['checkpoint'] + ' | ' + image + ' | ' + record + ' |')
lines += ['', 'All images are unchanged framebuffers after three completed render frames. Images show UI/world context only.', '',
          '## Playback and retained evidence', '',
          '- [Raw source/channel observations](rejoin/client/sound-observations.json) and [independent review](rejoin/independent-review.json) have **no screenshot**. OpenAL null output is not human listening.',
          '- All 87 previous originals, the original failed startup frame and their raw records are retained byte-for-byte. The beta.5 default and native switch proof, normal/compact UI matrix, beta.4 portal pass and beta.3 trainer/wild/PvP passes keep their original scopes; none were rerun.',
          '- [Exact original audit](archive-audit.json), [retained file hashes](reused-rejoin.json) and short disposable-server timing have **no screenshot**.', '', '## Limits', '']
lines += ['- ' + item for item in index['limitations'] + index['historical_visual_limits']]
if problems: lines += ['', '## Problems', ''] + ['- ' + item for item in problems]
(OUT / 'EVIDENCE.md').write_text('\n'.join(lines) + '\n')
if os.environ.get('GITHUB_STEP_SUMMARY'):
    with open(os.environ['GITHUB_STEP_SUMMARY'], 'a') as output:
        output.write(f'\n## One native Disconnect and rejoin on exact beta.5\n\nRun {RUN}; product `{SOURCE}`; harness `{COMMIT}`. '
                     f'Passed: {not problems}. {new_count} new and {index["reused_capture_count"]} retained original PNGs. '
                     'Actual audio assertions are in the raw channel trace and independent review, not the screenshots.\n')
if problems:
    raise SystemExit('Disconnect/rejoin evidence incomplete: ' + '; '.join(problems))
