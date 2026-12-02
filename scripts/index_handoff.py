"""Retain originals and independently review the actual native dimension/audio trace."""
import os
import re
import struct
from handoff_common import *

require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('CRMP_HANDOFF_ONLY') == 'true', 'Hosted evidence only')
OUT = ROOT / 'build/ci'
HANDOFF = OUT / 'handoff'
COMMIT, RUN, ATTEMPT = os.environ['GITHUB_SHA'], os.environ['GITHUB_RUN_ID'], os.environ['GITHUB_RUN_ATTEMPT']
RUN_URL = 'https://github.com/WeepingAngeIs/zC-R-M/actions/runs/' + RUN
ARTIFACT = 'crmp-evidence-' + RUN + '-' + ATTEMPT
EXPECTED = {1: 'crmp_local:pewter', 2: 'crmp_local:nether', 3: 'crmp_local:plains_night'}
DIMENSIONS = ['minecraft:overworld', 'minecraft:the_nether', 'minecraft:overworld']
problems = []


def get(path, default=None):
    try:
        return read(path) if path.is_file() else ({} if default is None else default)
    except Exception as error:
        problems.append(str(path.relative_to(ROOT)) + ': ' + str(error))
        return {} if default is None else default


def provenance(record):
    runtime = record.get('packagedRuntime', {})
    return (record.get('sourceCommit') == SOURCE and record.get('harnessCommit') == COMMIT
            and str(record.get('runId')) == RUN and str(record.get('runAttempt')) == ATTEMPT
            and runtime.get('jarSha256', record.get('jarSha256')) == JAR_SHA
            and runtime.get('productCommit', SOURCE) == SOURCE)


def png(path, shot):
    raw = path.read_bytes()
    require(len(raw) > 24 and raw[:8] == b'\x89PNG\r\n\x1a\n' and raw[12:16] == b'IHDR', 'Invalid original PNG')
    require(list(struct.unpack('>II', raw[16:24])) == [shot['width'], shot['height']], 'Wrong original dimensions')
    require(digest(path) == shot['sha256'], 'Original screenshot changed')


OUT.mkdir(parents=True, exist_ok=True)
reused = get(OUT / 'reused-handoff.json')
summary = get(HANDOFF / 'runtime-result.json')
if not (reused.get('success') is True and reused.get('jar_sha256') == (PRIOR_JAR_SHA if HANDOFF_FIX else JAR_SHA)
        and reused.get('run_id') == BASELINE_RUN and reused.get('original_captures_preserved') == BASELINE_CAPTURES
        and reused.get('trainer_forfeit_reused') is True and reused.get('wild_and_pvp_reused') is True):
    problems.append('Missing intact candidate and trainer/wild/PvP reuse record')
jar = ROOT / 'build/libs' / JAR_NAME
jar_verified = False
try:
    require(jar.stat().st_size == JAR_BYTES and digest(jar) == JAR_SHA, 'Exact candidate bytes changed')
    jar_verified = True
except Exception as error:
    problems.append(str(error))
for entry in reused.get('preserved_files', []):
    try:
        path = ROOT / safe_relative(entry['path'])
        require(path.stat().st_size == entry['bytes'] and digest(path) == entry['sha256'], 'Retained original changed: ' + entry['path'])
    except Exception as error:
        problems.append(str(error))
diagnostic_base = ROOT / safe_relative(reused['preserved_directory']) if HANDOFF_FIX and reused.get('preserved_directory') else ROOT
setup_diagnostic_path = diagnostic_base / 'build/ci/reused-setup-46933750622/retention.json'
setup_diagnostic = get(setup_diagnostic_path)
if setup_diagnostic.get('original_run') != '46933750622' or setup_diagnostic.get('jar_sha256') != (PRIOR_JAR_SHA if HANDOFF_FIX else JAR_SHA):
    problems.append('Missing original nonvisual setup diagnostic')
for entry in setup_diagnostic.get('files', []):
    try:
        path = diagnostic_base / safe_relative(entry['path'])
        require(path.stat().st_size == entry['bytes'] and digest(path) == entry['sha256'], 'Retained setup diagnostic changed')
    except Exception as error:
        problems.append(str(error))

captures = []
for old in reused.get('captures', []):
    entry = dict(old)
    try:
        png(ROOT / safe_relative(entry['screenshot_path']), entry['screenshot'])
    except Exception as error:
        entry.update(status='invalid screenshot', reason=str(error)); problems.append(str(error))
    captures.append(entry)
client = HANDOFF / 'client'
names = list(HANDOFF_CHECKPOINTS) + (['failure'] if (client / 'failure.json').exists() else [])
for name in names:
    path = client / (name + '.json')
    record = get(path)
    entry = {'checkpoint': 'dimension-handoff/' + name, 'result': str(path.relative_to(ROOT)) if path.exists() else None,
             'status': 'no screenshot', 'reason': 'Checkpoint not reached', 'reused_from_prior_run': False}
    shot = record.get('screenshot')
    if shot:
        try:
            expected_path = str((client / 'screenshots' / (name + '.png')).relative_to(ROOT))
            require(shot['path'] == expected_path and provenance(record), 'Capture run/JAR/path provenance differs')
            png(ROOT / safe_relative(expected_path), shot)
            if name != 'failure':
                require(shot.get('completedRenderFramesWaited', 0) >= 3 and shot.get('screen') == 'in_world'
                        and shot.get('capturePhase') == record.get('phase'), 'Wrong completed render checkpoint')
                expected_sequence = 1 if name in {'overworld-before', 'outbound-portal'} else 2 if name in {'nether-active', 'return-portal'} else 3
                require(record.get('sequence') == expected_sequence and record.get('dimension') == DIMENSIONS[expected_sequence - 1], 'Wrong screenshot dimension context')
            entry.update(status='captured', reason=None, screenshot=shot, screenshot_path=expected_path,
                         source_commit=SOURCE, harness_commit=COMMIT, run_id=RUN, run_attempt=ATTEMPT,
                         run_url=RUN_URL, packaged_jar_sha256=JAR_SHA,
                         scope='Unmodified actual framebuffer. Audio assertions have separate nonvisual observations.')
        except Exception as error:
            entry.update(status='invalid screenshot', reason=str(error)); problems.append(name + ': ' + str(error))
    captures.append(entry)

finished = get(client / 'finished.json')
sound = get(client / 'sound-observations.json')
server = get(HANDOFF / 'server/server-finished.json')
events, samples = sound.get('events', []), sound.get('samples', [])
dimensions = sound.get('dimensionSequence', [])
source_events = [event for event in events if event.get('kind') == 'PlayStreamingSourceEvent' and event.get('role') == 'ambient']
wrong_sources = [event for event in source_events if event.get('sequence', 0) > 0 and event.get('sound') != EXPECTED.get(event['sequence'])]
overlaps = [sample for sample in samples if len(sample.get('playing', [])) > 1]
vanilla = [sample for sample in samples if sample.get('ownsMusic') is True and any(item.get('role') == 'vanilla' for item in sample.get('playing', []))]
late = [sample for sample in samples if sample.get('sequence', 0) > 0 and sample['tick'] - sample['contextTick'] > 100
        and any(item.get('sound') != EXPECTED.get(sample['sequence']) for item in sample.get('playing', []))]
menu = [event for event in events if event.get('kind') in {'PlaySoundSourceEvent', 'PlayStreamingSourceEvent'}
        and event.get('role') == 'menu' and event.get('requestedSequence', 0) > 0]
reviews = []
for sequence, expected in EXPECTED.items():
    starts = [event for event in source_events if event.get('sequence') == sequence]
    playing = [sample for sample in samples if sample.get('sequence') == sequence
               and any(item.get('sound') == expected for item in sample.get('playing', []))]
    first = starts[0] if starts else {}
    elapsed = first.get('tick', 10000) - first.get('contextTick', 0)
    checkpoint = get(client / ({1: 'overworld-before', 2: 'nether-active', 3: 'overworld-return'}[sequence] + '.json'))
    entry_pcm = dimensions[sequence - 1].get('pcmBytesAtEntry', 0) if len(dimensions) >= sequence else 0
    pcm_delta = checkpoint.get('mp3PlaybackPcmBytes', 0) - entry_pcm
    reviews.append({'sequence': sequence, 'dimension': DIMENSIONS[sequence - 1], 'expected': expected,
                    'first_source': first.get('sound'), 'first_source_tick': first.get('tick'),
                    'context_tick': first.get('contextTick'), 'ticks_to_first_source': elapsed,
                    'current_pool_playing_samples': len(playing), 'new_pcm_bytes_at_checkpoint': pcm_delta,
                    'success': first.get('sound') == expected and elapsed <= 100 and len(playing) >= 25 and pcm_delta > 0})
controls = sound.get('negativeControls', [])
transitions = server.get('transitions', [])
native_portals = (len(transitions) == 2 and all(item.get('dimensionMatchesPlayer') is True
                  and item.get('portalFrameInStack') is True and item.get('from') == DIMENSIONS[index]
                  and item.get('to') == DIMENSIONS[index + 1] for index, item in enumerate(transitions)))
commands = []
command_file = HANDOFF / 'fixture-commands.jsonl'
if command_file.exists():
    import json
    commands = [json.loads(line)['command'] for line in command_file.read_text().splitlines() if line]
teleports = [command for command in commands if re.search(r'\b(?:tp|teleport)\b', command)]
normal_path = teleports == ['tp CRMPBattle 0.5 100 0.5 0 0'] and finished.get('ordinaryPortalMovement') is True and finished.get('administrativeDimensionTeleport') is False
missing = [name for name in HANDOFF_CHECKPOINTS if not any(entry['checkpoint'] == 'dimension-handoff/' + name and entry['status'] == 'captured' for entry in captures)]
passed = bool(summary.get('success') is True and finished.get('success') is True and server.get('success') is True
              and provenance(finished) and provenance(sound) and provenance(server)
              and [item.get('dimension') for item in dimensions] == DIMENSIONS and native_portals and normal_path
              and all(review['success'] for review in reviews)
              and not (wrong_sources or overlaps or vanilla or late or menu or missing or sound.get('error'))
              and all(sound.get(name) == 0 for name in ('overlapSamples', 'vanillaAfterOwnership', 'wrongAmbientSourceEvents', 'lateOutgoingSamples', 'menuSourcesAfterJoin'))
              and len(controls) == 3 and {item.get('sequence') for item in controls} == {1, 2, 3}
              and all(item.get('cancelled') is True and item.get('inactive') is True for item in controls))
review = {'success': passed, 'source_commit': SOURCE, 'harness_commit': COMMIT, 'run_id': RUN, 'jar_sha256': JAR_SHA,
          'channel_samples': len(samples), 'overlap_samples': len(overlaps), 'wrong_ambient_source_events': len(wrong_sources),
          'late_outgoing_samples': len(late), 'vanilla_after_ownership': len(vanilla), 'menu_sources_after_join': len(menu),
          'pre_ownership_vanilla_samples': sound.get('preOwnershipVanilla', 0), 'dimension_pools': reviews,
          'native_portal_transitions': native_portals, 'normal_movement_path': normal_path,
          'required_captures_missing': missing, 'screenshot': None,
          'scope': 'Independent source/OpenAL review and authoritative native portal stack. No screenshot or human listening for these assertions.'}
write(HANDOFF / 'independent-review.json', review)
if summary.get('success') is True:
    if not passed:
        problems.append('Claimed successful handoff lacks complete portal/audio/capture evidence')
    if summary.get('source_commit') != SOURCE or summary.get('harness_commit') != COMMIT or summary.get('jar_sha256') != JAR_SHA or summary.get('private_recordings_used') is not False:
        problems.append('Successful runtime provenance or private-audio scope differs')

forbidden = {'.mp3', '.ogg', '.wav', '.flac', '.m4a', '.zip', '.7z', '.rar', '.exe', '.dll', '.so', '.dylib', '.bat', '.ps1', '.class', '.dat', '.mca', '.mcr'}
secrets = [re.compile(r'\bgh[pousr]_[A-Za-z0-9]{30,}\b'), re.compile(r'\bgithub_pat_[A-Za-z0-9_]{30,}\b'),
           re.compile(r'\bAKIA[A-Z0-9]{16}\b'), re.compile(r'-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----')]
privacy = []
checked = 0
for directory in (OUT, ROOT / 'build/libs', ROOT / 'build/reports', ROOT / 'build/test-results'):
    for path in directory.rglob('*'):
        if path.is_symlink():
            privacy.append('Linked evidence: ' + str(path.relative_to(ROOT)))
        if not path.is_file():
            continue
        checked += 1
        if path.suffix.lower() in forbidden or path.suffix.lower() == '.jar' and (path != jar or not jar_verified):
            privacy.append('Unexpected audio/archive/executable/world file: ' + str(path.relative_to(ROOT)))
        if path.suffix.lower() in {'.json', '.jsonl', '.log', '.txt', '.xml', '.md', '.html', '.js'}:
            if any(pattern.search(path.read_text(errors='replace')) for pattern in secrets):
                privacy.append('Possible credential material: ' + str(path.relative_to(ROOT)))
problems += privacy
if os.environ.get('GITHUB_OUTPUT'):
    with open(os.environ['GITHUB_OUTPUT'], 'a') as output:
        output.write('upload_safe=' + ('false' if privacy else 'true') + '\n')
index = {'artifact_name': ARTIFACT, 'source_commit': SOURCE, 'harness_commit': COMMIT, 'run_id': RUN, 'run_attempt': ATTEMPT,
         'run_url': RUN_URL, 'runtime_success': passed and not problems,
         'tested_jar': {'file': 'build/libs/' + JAR_NAME, 'bytes': JAR_BYTES, 'sha256': JAR_SHA, 'source_commit': SOURCE, 'rebuilt_in_this_run': HANDOFF_FIX},
         'dimension_handoff': review, 'captures': captures,
         'new_capture_count': sum(entry['status'] == 'captured' and not entry['reused_from_prior_run'] for entry in captures),
         'reused_capture_count': sum(entry['status'] == 'captured' and entry['reused_from_prior_run'] for entry in captures),
         'trainer_reused_from_run': '46867473084', 'wild_and_pvp_reused_from_run': '46850547033', 'wild_victory_reused_from_run': '46834333650',
         'setup_diagnostic_retained': setup_diagnostic,
         'focused_tests_reused': 5, 'focused_tests_run_id': '46833256843', 'historical_beta2_tests_reused': 78,
         'focused_tests_scope': 'Historical beta.3 tests; not beta.4 test passes' if HANDOFF_FIX else 'Reused exact beta.3 tests',
         'candidate_unit_tests_executed_this_run': 0,
         'dependencies': summary.get('dependencies', []), 'server_timing': server,
         'privacy_scope_files_checked': checked, 'upload_scope_safe': not privacy, 'problems': problems,
         'historical_visual_limits': reused.get('historical_visual_limits', []),
         'headless_checks': [
             {'scenario': 'Actual source/channel exclusivity and destination pools', 'screenshot': None, 'evidence': 'handoff/independent-review.json and handoff/client/sound-observations.json'},
             {'scenario': 'Authoritative native portal transitions and server timing', 'screenshot': None, 'evidence': 'handoff/server/server-dimension-1.json, server-dimension-2.json and server-finished.json'},
             {'scenario': 'Exact JAR, prior originals, completed candidate tests', 'screenshot': None, 'evidence': 'reused-handoff.json, archive-audit.json and historically scoped reports'}],
         'limitations': summary.get('limitations', ['Incomplete runtime; inspect original failure records and logs.'])}
write(OUT / 'evidence-index.json', index)
if HANDOFF_FIX and passed and not problems:
    candidate = get(OUT / 'handoff-candidate.json')
    candidate.update(runtime_verification='native dimension round trip passed', runtime_run_id=RUN)
    write(OUT / 'handoff-candidate.json', candidate)
lines = ['# Exact ' + ('beta.4' if HANDOFF_FIX else 'beta.3') + ' native dimension handoff evidence', '',
         f'- Run: [{RUN}, attempt {ATTEMPT}]({RUN_URL})', f'- Artifact: `{ARTIFACT}`',
         f'- Product: `{SOURCE}`; separate harness: `{COMMIT}`', f'- Exact JAR: `{JAR_NAME}` ({JAR_BYTES} bytes)',
         f'- JAR SHA-256: `{JAR_SHA}`', f'- Handoff verified: `{index["runtime_success"]}`', '',
         'Only the new native Nether portal round trip ran. Completed trainer/wild/PvP, defaults/reload and focused-test evidence was retained with its original product/run scope. Historical beta.3 passes are not beta.4 passes. Both new client and dedicated server loaded the exact packaged candidate.', '',
         '## Original screenshots', '', '| Scenario | Original PNG | Paired result |', '|---|---|---|']
for entry in captures:
    if entry['reused_from_prior_run']:
        continue
    shot = '[PNG](' + entry['screenshot_path'].removeprefix('build/ci/') + ')' if entry['status'] == 'captured' else '**No screenshot**'
    paired = '[JSON](' + entry['result'].removeprefix('build/ci/') + ')' if entry['result'] else 'Not reached'
    lines.append('| ' + entry['checkpoint'] + ' | ' + shot + ' | ' + paired + ' |')
lines += ['', 'Screenshots are unmodified actual framebuffers after completed render frames. They show context, not proof of sound or exclusivity.', '',
          '## Nonvisual results — no screenshots', '',
          '- [Independent audio and native-path review](handoff/independent-review.json), [source/channel trace](handoff/client/sound-observations.json), and [server results](handoff/server/server-finished.json). OpenAL null output; no human listening.',
          '- [Candidate and retained evidence verification](reused-handoff.json), [archive audit](archive-audit.json), and preserved original candidate test reports.', '',
          '- [Original setup-only diagnostic](' + str(setup_diagnostic_path.relative_to(OUT)) + '): run 46933750622 stopped on an RCON reply assertion before client launch. No screenshot or handoff pass is attributed to it.', '',
          f'All {BASELINE_CAPTURES} retained PNGs retain their exact bytes, actual run and scope, including previous failures and the two limited early primary PvP frames. Relocated paths are indexed in `evidence-index.json`.', '',
          '## Remaining scope', '']
lines += ['- ' + item for item in index['limitations'] + index['historical_visual_limits']]
if problems:
    lines += ['', '## Problems', ''] + ['- ' + item for item in problems]
(OUT / 'EVIDENCE.md').write_text('\n'.join(lines) + '\n')
if os.environ.get('GITHUB_STEP_SUMMARY'):
    with open(os.environ['GITHUB_STEP_SUMMARY'], 'a') as output:
        output.write(f'\n## Native dimension handoff\n\nVerified: `{index["runtime_success"]}`. Artifact `{ARTIFACT}`; new originals {index["new_capture_count"]}; retained originals {index["reused_capture_count"]}. See `build/ci/EVIDENCE.md`.\n')
if problems:
    raise SystemExit('\n'.join(problems))
