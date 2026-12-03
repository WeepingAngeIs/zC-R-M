"""Independently review exact-beta.5 native wild audio and original framebuffers."""
import os
import re
import struct
from wild_beta5_common import *

require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('CRMP_WILD_BETA5') == 'true', 'Hosted wild-beta.5 evidence only')
OUT = ROOT / 'build/ci'
CASE = OUT / 'wild-beta5'
CLIENT = CASE / 'client'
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


def identity(record, server=False):
    require(record.get('sourceCommit') == SOURCE and record.get('harnessCommit') == COMMIT
            and str(record.get('runId')) == RUN and str(record.get('runAttempt')) == ATTEMPT, 'Wrong observation provenance')
    if not server:
        runtime = record.get('packagedRuntime', {})
        require(runtime.get('jarSha256') == JAR_SHA and runtime.get('jarBytes') == JAR_BYTES
                and runtime.get('productCommit') == SOURCE and runtime.get('minecraft') == '1.21.1'
                and runtime.get('neoForge') == '21.1.249' and runtime.get('java', '').startswith('21.')
                and runtime.get('cobblemon') in ('1.8.4', '1.8.4+1.21.1') and runtime.get('kotlinForForge') == '5.13.0'
                and runtime.get('sourceClassesOnRuntimeClasspath') is False
                and runtime.get('externalJLayerOnRuntimeClasspath') is False, 'Wrong exact-candidate/runtime identity')


def review_audio(data, finished):
    identity(data)
    require(data.get('success') is True and not data.get('error'), 'Audio observer did not complete')
    events, samples = data['events'], data['samples']
    require(len(samples) == data['channelSamples'] and len(samples) >= 300 and samples[-1]['cause'] == 'final', 'Incomplete frozen channel trace')
    starts = [e for e in events if e['kind'] in ('PlayStreamingSourceEvent', 'PlaySoundSourceEvent')]
    battle_sources = [e for e in starts if e['role'] == 'battle']
    require(len(battle_sources) == data['actualBattleSourceEvents'] == 1, 'Native battle channel did not start exactly once')
    battle = battle_sources[0]
    require(battle['sound'] == 'cobblemon:battle.pvw.default' and battle['resolvedSound'] == 'crmp_ci:battle_loop'
            and battle['class'] == 'com.cobblemon.mod.common.client.sound.instances.BattleMusicInstance',
            'Not the configured native battle channel with approved CC0 override')
    returns = [e for e in starts if e['role'] == 'ambient' and e['tick'] >= battle['tick']]
    require(len(returns) == data['postBattleAmbientSourceEvents'] == 1 and returns[0]['sound'] == 'crmp_local:plains_night'
            and returns[0]['tick'] == data['firstPostBattleSourceTick']
            and data['firstPostBattleSound'] == 'crmp_local:plains_night', 'Not exactly one intended ambient return')
    returned = returns[0]
    require(battle['tick'] <= data['battleStartTick'] < data['battleEndTick'] < returned['tick'] <= finished['ticks']
            and data['lastBattlePlayingTick'] < returned['tick'], 'Wrong observed battle/fade/ambient order')
    require(100 <= finished['ticks'] - returned['tick'] < 150, 'Exactly-once window must finish before the eight-second fixture naturally ends')
    active = lambda sample: [p for p in sample['observedOwners'] if p['state'] in ('playing', 'paused')]
    overlaps = [s for s in samples if len(s['playing']) > 1]
    duplicates = [s for s in samples if len(s['playing']) + len(s['zeroGainPlaying']) > 1]
    vanilla = [s for s in samples if s['crmpSourceObserved'] and any(p['role'] == 'vanilla' for p in active(s))]
    stale = [s for s in samples if s['battleSourceEventsObserved'] > 0 and any(
        p['role'] == 'menu' or p['role'] == 'ambient' and p['sound'] != 'crmp_local:plains_night'
        or s['tick'] >= returned['tick'] and p['role'] == 'battle' for p in active(s))]
    only = lambda s, sound: len(s['playing']) == 1 and s['playing'][0]['sound'] == sound
    baseline = [s for s in samples if s['battleSourceEventsObserved'] == 0 and only(s, 'crmp_local:pewter')]
    battle_playing = [s for s in samples if only(s, 'cobblemon:battle.pvw.default')]
    after = [s for s in samples if s['battleSourceEventsObserved'] > 0 and only(s, 'crmp_local:plains_night')]
    require(not (overlaps or duplicates or vanilla or stale), 'Raw trace includes doubled, vanilla or stale music')
    require(len(baseline) >= 10 and len(battle_playing) == data['battlePlayingSamples'] and len(battle_playing) >= 100
            and len(after) == data['postBattlePlayingSamples'] and len(after) >= 80, 'Insufficient actual entry/battle/return playback samples')
    require(all(data.get(k) == 0 for k in ('overlapSamples', 'duplicateChannels', 'staleActiveOwners',
                                          'staleAmbientSourceEvents', 'staleAmbientPlayingSamples', 'vanillaPlayingSamples')),
            'Observer counters disagree with raw review')
    require(all(s['playing'][0]['ownerSerial'] == battle['ownerSerial'] for s in battle_playing)
            and all(s['playing'][0]['ownerSerial'] == returned['ownerSerial'] for s in after), 'Unexpected replacement owner during battle or return')
    for sample in samples:
        for item in sample['playing']:
            require(item['state'] == 'playing' and item['gain'] > .000001 and isinstance(item['source'], int)
                    and isinstance(item['ownerSerial'], int), 'Not an actual nonzero-gain OpenAL source')
    controls = data['vanillaNegativeControls']
    require([e['scenario'] for e in controls] == ['ambient-before-battle', 'actual-battle', 'ambient-after-battle']
            and all(e['inactiveImmediately'] for e in controls)
            and all(e['crmpSuppressionIncrement'] == 1 and e['neoForgeEventObserved'] for e in (controls[0], controls[2])),
            'Missing native-stack vanilla negative controls')
    inputs = finished['inputs']
    require([(i['type'], i.get('key', i.get('value'))) for i in inputs] == [
        ('registered key press', 'R'), ('registered key release', 'R'),
        ('native battle tile click/release', 'fight'), ('native battle tile click/release', 'thunderbolt')],
        'Native wild entry and victory controls were not used exactly once')
    require(inputs[0]['tick'] < battle['tick'] <= inputs[2]['tick'] < inputs[3]['tick'] < data['battleEndTick'], 'Native input/battle order differs')
    return {'success': True, 'source_commit': SOURCE, 'harness_commit': COMMIT, 'run_id': RUN, 'jar_sha256': JAR_SHA,
            'battle_sound': battle['sound'], 'battle_resolved_sound': battle['resolvedSound'],
            'battle_source_events': len(battle_sources), 'battle_source_id': battle['source'], 'battle_owner_serial': battle['ownerSerial'],
            'battle_source_tick': battle['tick'], 'battle_observed_tick': data['battleStartTick'], 'client_battle_end_tick': data['battleEndTick'],
            'last_battle_playing_tick': data['lastBattlePlayingTick'], 'first_ambient_return_tick': returned['tick'],
            'ambient_return_sound': returned['sound'], 'ambient_return_source_events': len(returns),
            'ambient_return_source_id': returned['source'], 'ambient_return_owner_serial': returned['ownerSerial'],
            'post_return_client_ticks': finished['ticks'] - returned['tick'],
            'baseline_playing_samples': len(baseline), 'battle_playing_samples': len(battle_playing), 'return_playing_samples': len(after),
            'channel_samples': len(samples), 'overlap_samples': len(overlaps), 'duplicate_channels': len(duplicates),
            'stale_samples': len(stale), 'vanilla_after_ownership': len(vanilla), 'vanilla_negative_controls': controls,
            'screenshot': None, 'scope': 'Independent review of actual source ownership and OpenAL state/gain on null output. No screenshot or audible/human-listening proof.'}


OUT.mkdir(parents=True, exist_ok=True)
jar_verified = False
try:
    tested = candidate(); jar_verified = True
except Exception as error:
    tested = {}; problems.append(str(error))
jar = ROOT / 'build/libs' / JAR_NAME
reused = get(OUT / 'reused-wild-beta5.json')
summary = get(CASE / 'runtime-result.json')
finished = get(CLIENT / 'battle-finished.json')
server = get(CASE / 'server/server-timing.json')
audio = get(CLIENT / 'sound-observations.json')
if not (reused.get('success') is True and reused.get('run_id') == BASE_RUN and reused.get('jar_sha256') == JAR_SHA
        and reused.get('original_captures_preserved') == 93 and reused.get('exact_candidate_reused') is True):
    problems.append('Missing exact beta.5 and 93 original evidence retention gate')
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
    item = {'checkpoint': 'wild-beta5/' + name, 'result': str(path.relative_to(ROOT)) if path.exists() else None,
            'status': 'no screenshot', 'reason': 'Checkpoint not reached', 'reused_from_prior_run': False}
    shot = record.get('screenshot')
    if shot:
        try:
            identity(record)
            expected_path = str((CLIENT / 'screenshots' / (name + '.png')).relative_to(ROOT))
            require(shot['path'] == expected_path, 'Wrong original image path')
            png(ROOT / safe_relative(expected_path), shot)
            if name != 'failure':
                world = name in ('battle-pre-ambient', 'battle-ambient-return')
                screen = 'in_world' if world else 'com.cobblemon.mod.common.client.gui.battle.BattleGUI'
                require([shot['width'], shot['height']] == [854, 480] and [shot['guiWidth'], shot['guiHeight']] == [427, 240]
                        and shot['screen'] == screen and shot.get('completedRenderFramesWaited', 0) >= 3,
                        'Wrong completed-render checkpoint context')
                require(record.get('selectedPreset') == 'auto' and record.get('resolvedPreset') == 'unyielding'
                        and record.get('dimension') == 'minecraft:overworld', 'Wrong eligible ambient preset')
                if world:
                    expected = 'crmp_local:pewter' if name == 'battle-pre-ambient' else 'crmp_local:plains_night'
                    require(record.get('sound') == expected and record.get('voicePlaying') is True
                            and record['battleState']['active'] is False, 'Wrong entry/return world music context')
                else:
                    require(record['battleState']['active'] and record['battleState']['wildActorPresent']
                            and not record['battleState']['spectating'] and not record.get('voicePlaying'), 'Not an actual exclusive native wild battle')
                if name in ('battle-priority', 'battle-move-ui', 'battle-ambient-return'):
                    require(record['biome'] == 'minecraft:beach' and record['dayTime'] % 24000 == 18000, 'Current nighttime context missing')
            item.update(status='captured', reason=None, screenshot=shot, screenshot_path=expected_path,
                        source_commit=SOURCE, harness_commit=COMMIT, run_id=RUN, run_attempt=ATTEMPT,
                        run_url=RUN_URL, packaged_jar_sha256=JAR_SHA,
                        scope='Original rendered world/native battle UI; separate raw channel/server records establish audio and victory.')
        except Exception as error:
            item.update(status='invalid screenshot', reason=str(error)); problems.append(name + ': ' + str(error))
    captures.append(item)
new_count = sum(c['status'] == 'captured' and not c['reused_from_prior_run'] for c in captures)
review = {'success': False, 'screenshot': None}
try:
    identity(finished)
    require(summary.get('success') is True and finished.get('success') is True and new_count == 5
            and finished.get('screen') == 'in_world' and finished.get('mp3Failures') == 0, 'Exact runtime or original captures incomplete')
    before = get(CLIENT / 'battle-pre-ambient.json')
    require(finished.get('localPackSha256') == before.get('localPackSha256')
            and finished.get('localPackSha256') == get(CASE / 'fixture-provenance.json').get('legacy_fixture_sha256')
            and finished.get('mp3PlaybackPcmBytes', 0) > before.get('mp3PlaybackPcmBytes', 0), 'Synthetic pack identity/fresh decoded return missing')
    ready = get(CASE / 'server/server-ready.json')
    begun = get(CASE / 'server/server-battle-started.json')
    ended = get(CASE / 'server/server-battle-ended.json')
    for record in (ready, begun, ended, server):
        identity(record, server=True)
        require(record.get('case') == 'wild-victory', 'Wrong authoritative battle case')
    require(ready.get('success') is True and ready.get('jarSha256') == JAR_SHA
            and begun['battleId'] == ended['battleId'] == finished['battleId']
            and ended['endResult'] == 'VICTORY' and ended['ended'] and ended['isPvW']
            and not ended['isPvN'] and not ended['isPvP'] and not ended['fled'] and not ended['forfeited']
            and server['battleObserved'] and server['battleEnded'], 'Dedicated server did not witness the same native wild victory')
    dependencies = {d['id']: d for d in summary['dependencies']}
    require(dependencies['cobblemon']['version'] == '1.8.4+1.21.1'
            and dependencies['cobblemon']['sha256'] == '89306baca7b4332fc4dcc448507b45ca0133254c70f77990a63c500ed9a7b863'
            and dependencies['kotlinforforge']['version'] == '5.13.0'
            and dependencies['kotlinforforge']['sha256'] == '1aa52c3e992d8ee4d1b9e9bdb0c62bf7ad03845195136d63f312ade6f30809de', 'Exact approved dependencies differ')
    review = review_audio(audio, finished)
    review.update(battle_id=finished['battleId'], authoritative_result=ended['endResult'],
                  server_battle_start_tick=begun['serverTick'], server_battle_end_tick=ended['serverTick'])
except Exception as error:
    review['error'] = str(error); problems.append(str(error))
write(CASE / 'independent-review.json', review)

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
         'native_wild_victory': review, 'rejoin_reused_from_run': BASE_RUN,
         'default_and_ui_playback_reused_from_run': '46951028324', 'portal_reused_from_run': '46934607152',
         'trainer_reused_from_run': '46867473084', 'wild_flee_and_pvp_reused_from_run': '46850547033',
         'dependencies': summary.get('dependencies', []), 'server_timing': server,
         'production_rebuilt': False, 'candidate_unit_tests_executed_this_run': 0,
         'privacy_scope_files_checked': checked, 'upload_scope_safe': not privacy, 'problems': problems,
         'historical_visual_limits': reused.get('historical_visual_limits', []),
         'limitations': summary.get('limitations', ['Runtime incomplete; no passing playback claim.']),
         'headless_checks': [{'scenario': 'Actual battle/ambient source ownership, exact-once return and no overlap', 'screenshot': None,
                              'evidence': 'wild-beta5/client/sound-observations.json, wild-beta5/independent-review.json'},
                             {'scenario': 'Native server BattleRegistry victory, exact JAR/dependencies and original evidence hashes', 'screenshot': None,
                              'evidence': 'wild-beta5/server, archive-audit.json, wild-beta5/dependencies.json, reused-wild-beta5.json'}]}
write(OUT / 'evidence-index.json', index)
lines = ['# Exact beta.5 native wild encounter', '', f'- Run: [{RUN}, attempt {ATTEMPT}]({RUN_URL})',
         f'- Artifact: `{ARTIFACT}`', f'- Product: `{SOURCE}`; observer harness: `{COMMIT}`',
         f'- Unchanged candidate: `{JAR_NAME}`, {JAR_BYTES} bytes, SHA-256 `{JAR_SHA}`',
         '- Runtime verified: `' + str(index['runtime_success']) + '`', '',
         'One registered R challenge against a real wild Magikarp, native Fight and Thunderbolt, and server-confirmed victory. Current nighttime beach is selected after battle instead of the old daytime plains slot. Only observer/driver classes were compiled. All audio is the existing approved original CC0 fixture; no private recordings.', '',
         '## Original screenshots', '', '| Scenario | Original PNG | Paired record |', '|---|---|---|']
for capture in captures:
    if capture['reused_from_prior_run']: continue
    image = '[PNG](' + capture['screenshot_path'].removeprefix('build/ci/') + ')' if capture['status'] == 'captured' else '**No screenshot**'
    record = '[JSON](' + capture['result'].removeprefix('build/ci/') + ')' if capture['result'] else 'Not reached'
    lines.append('| ' + capture['checkpoint'] + ' | ' + image + ' | ' + record + ' |')
lines += ['', 'All new frames are unchanged Minecraft framebuffers after three completed render frames; they establish visual context, not audible sound.', '',
          '## Channel and retained evidence', '',
          '- [Raw source/channel trace](wild-beta5/client/sound-observations.json) and [independent review](wild-beta5/independent-review.json): **no screenshot**. OpenAL null output is not audible or human-listening proof.',
          '- [Server registry victory](wild-beta5/server/server-battle-ended.json) and timing: **no screenshot**.',
          '- All 93 prior original frames and raw records are retained byte-for-byte with original run/candidate scopes. No prior config/default/portal/rejoin/trainer/PvP/flee case was rerun.',
          '- Generated CC0 audio, fixture packs, dependency binaries and disposable worlds/player data are excluded from this evidence artifact.', '', '## Limits', '']
lines += ['- ' + item for item in index['limitations'] + index['historical_visual_limits']]
if problems: lines += ['', '## Problems', ''] + ['- ' + item for item in problems]
(OUT / 'EVIDENCE.md').write_text('\n'.join(lines) + '\n')
if os.environ.get('GITHUB_STEP_SUMMARY'):
    with open(os.environ['GITHUB_STEP_SUMMARY'], 'a') as output:
        output.write(f'\n## One native wild encounter on exact beta.5\n\nRun {RUN}; product `{SOURCE}`; harness `{COMMIT}`. '
                     f'Passed: {not problems}. {new_count} new and {index["reused_capture_count"]} retained original PNGs. '
                     'Audio assertions come from the frozen source/channel trace, not screenshots or listening.\n')
if problems:
    raise SystemExit('Native wild-beta.5 evidence incomplete: ' + '; '.join(problems))
