"""Index the bounded original mixed PCM and retain all earlier evidence."""
import os
import re
import struct
from analyze_pcm_output import wav_data
from pcm_switch_common import *

require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('CRMP_PCM_SWITCH') == 'true', 'Hosted mixed-output evidence only')
OUT = ROOT / 'build/ci'
CASE = OUT / 'pcm-switch'
CLIENT = CASE / 'client'
COMMIT, RUN, ATTEMPT = os.environ['GITHUB_SHA'], os.environ['GITHUB_RUN_ID'], os.environ['GITHUB_RUN_ATTEMPT']
RUN_URL = 'https://github.com/WeepingAngeIs/zC-R-M/actions/runs/' + RUN
ARTIFACT = 'crmp-evidence-' + RUN + '-' + ATTEMPT
problems, privacy, captures = [], [], []


def get(path):
    try:
        return read(path) if path.is_file() else {}
    except Exception as error:
        problems.append(str(path.relative_to(ROOT)) + ': ' + str(error)); return {}


def png(path, shot):
    raw = path.read_bytes()
    require(raw[:8] == b'\x89PNG\r\n\x1a\n' and raw[12:16] == b'IHDR', 'Invalid original PNG')
    require(list(struct.unpack('>II', raw[16:24])) == [shot['width'], shot['height']] and digest(path) == shot['sha256'], 'Original image changed')


def identity(record, server=False):
    require(record.get('sourceCommit') == SOURCE and record.get('harnessCommit') == COMMIT
            and str(record.get('runId')) == RUN and str(record.get('runAttempt')) == ATTEMPT, 'Wrong observation provenance')
    if not server:
        value = record.get('packagedRuntime', {})
        require(value.get('jarSha256') == JAR_SHA and value.get('jarBytes') == JAR_BYTES
                and value.get('productCommit') == SOURCE and value.get('minecraft') == '1.21.1'
                and value.get('neoForge') == '21.1.249' and value.get('java', '').startswith('21.')
                and value.get('cobblemon') in ('1.8.4', '1.8.4+1.21.1') and value.get('kotlinForForge') == '5.13.0'
                and value.get('sourceClassesOnRuntimeClasspath') is False
                and value.get('externalJLayerOnRuntimeClasspath') is False, 'Wrong exact packaged runtime')


OUT.mkdir(parents=True, exist_ok=True)
jar_verified = False
try:
    tested = candidate(); jar_verified = True
except Exception as error:
    tested = {}; problems.append(str(error))
jar = ROOT / 'build/libs' / JAR_NAME
reused = get(OUT / 'reused-pcm-switch.json')
runtime = get(CASE / 'runtime-result.json')
finished = get(CLIENT / 'finished.json')
trace = get(CLIENT / 'sound-observations.json')
analysis = get(CASE / 'pcm-analysis.json')
backend = get(CASE / 'backend-preflight.json')
if not (reused.get('success') is True and reused.get('run_id') == BASE_RUN and reused.get('jar_sha256') == JAR_SHA
        and reused.get('original_captures_preserved') == 100 and reused.get('exact_candidate_reused') is True):
    problems.append('Missing exact candidate and 100 original evidence retention gate')
for old in reused.get('preserved_files', []):
    try:
        path = ROOT / safe_relative(old['path'])
        require(digest(path) == old['sha256'] and path.stat().st_size == old['bytes'], 'Retained bytes changed: ' + old['path'])
    except Exception as error:
        problems.append(str(error))
for old in reused.get('captures', []):
    item = dict(old)
    try: png(ROOT / safe_relative(item['screenshot_path']), item['screenshot'])
    except Exception as error:
        item.update(status='invalid screenshot', reason=str(error)); problems.append(str(error))
    captures.append(item)
for name in list(CHECKPOINTS) + (['failure'] if (CLIENT / 'failure.json').exists() else []):
    path = CLIENT / (name + '.json'); record = get(path); shot = record.get('screenshot')
    item = {'checkpoint': 'pcm-switch/' + name, 'result': str(path.relative_to(ROOT)) if path.exists() else None,
            'status': 'no screenshot', 'reason': 'Checkpoint not reached', 'reused_from_prior_run': False}
    if shot:
        try:
            identity(record)
            expected_path = str((CLIENT / 'screenshots' / (name + '.png')).relative_to(ROOT))
            require(shot['path'] == expected_path, 'Wrong original capture path'); png(ROOT / safe_relative(expected_path), shot)
            if name != 'failure':
                after = name == 'after-switch'
                screen = 'dev.anya.crmp.client.PresetScreen' if name == 'switch-control' else 'in_world'
                require([shot['width'], shot['height']] == [1280, 720] and shot['screen'] == screen
                        and shot['completedRenderFramesWaited'] >= 3 and record['logins'] == 1
                        and record['biome'] == 'minecraft:plains' and record['dimension'] == 'minecraft:overworld'
                        and record['dayTime'] % 24000 == 6000 and record['masterVolume'] == 1
                        and record['selectedPreset'] == ('custom' if after else 'auto')
                        and record['resolvedPreset'] == ('custom' if after else 'unyielding')
                        and record['sound'] == (AFTER_SOUND if after else BEFORE_SOUND) and record['voicePlaying'], 'Wrong actual native switch context')
                if name == 'switch-control':
                    require(any(w['label'] == 'Custom JSON' and w['active'] for w in record['widgets']), 'Missing native alternate control')
            item.update(status='captured', reason=None, screenshot=shot, screenshot_path=expected_path,
                        source_commit=SOURCE, harness_commit=COMMIT, run_id=RUN, run_attempt=ATTEMPT,
                        run_url=RUN_URL, packaged_jar_sha256=JAR_SHA,
                        scope='Unmodified rendered scene; actual mixed samples and controls are in the separate original WAV and analysis.')
        except Exception as error:
            item.update(status='invalid screenshot', reason=str(error)); problems.append(str(error))
    captures.append(item)
new_count = sum(c['status'] == 'captured' and not c['reused_from_prior_run'] for c in captures)
capture = CASE / 'switch-output.wav'
capture_verified = False
try:
    identity(finished); identity(trace)
    require(runtime.get('success') is True and finished.get('success') is True and trace.get('success') is True
            and new_count == 3 and backend.get('success') is True and not backend['additional_audio_backend_installed'], 'Mixed-output runtime incomplete')
    require(analysis.get('success') is True and analysis.get('source_commit') == SOURCE
            and analysis.get('harness_commit') == COMMIT and analysis.get('run_id') == RUN and analysis.get('jar_sha256') == JAR_SHA,
            'Missing exact original mixer waveform analysis')
    require(analysis['captured_file'] == str(capture.relative_to(ROOT)) and analysis['captured_sha256'] == digest(capture)
            and analysis['captured_bytes'] == capture.stat().st_size <= 3000000
            and 3.0 <= analysis['duration_seconds'] <= 15.0, 'Original bounded capture differs')
    pcm, _ = wav_data(capture.read_bytes())
    import hashlib
    require(hashlib.sha256(pcm).hexdigest() == analysis['captured_pcm_sha256'], 'Actual recorded PCM frames changed')
    for label, segment in analysis['analysis_segments'].items():
        first = segment['clip_start_frame'] * 4; last = first + segment['frames'] * 4
        require(segment['frames'] == 48000 and hashlib.sha256(pcm[first:last]).hexdigest() == segment['raw_pcm_sha256'], 'Analyzed samples differ from original capture: ' + label)
    capture_verified = True  # Verified original CC0 media remains safe evidence even if a later runtime assertion fails.
    samples = trace['samples']
    require(samples and samples[-1]['cause'] == 'final'
            and trace['overlaps'] == trace['wrongMusic'] == trace['nonMusicSources'] == trace['oldAfterAlternate'] == 0
            and not trace.get('error') and trace['device']['requestedDriver'] == 'wave', 'Source trace did not complete cleanly')
    observed = [s for s in samples if s['armedTick'] >= 0]
    require(len(observed) >= 60 and all(len(s['active']) <= 1 and all(a['sound'] in (BEFORE_SOUND, AFTER_SOUND) for a in s['active']) for s in observed),
            'Unexpected, duplicate, vanilla or fallback source across native handoff')
    require(all(s['listenerGain'] > .99 for s in observed) and finished['masterVolume'] == 1 and finished['logins'] == 1,
            'Unexpected volume manipulation or extra join')
    require(finished['selectedPreset'] == finished['resolvedPreset'] == 'custom' and finished['sound'] == AFTER_SOUND
            and finished['rule'] == 'ci_alternate_day' and finished['voicePlaying'] and finished['mp3Failures'] == 0,
            'Native alternate not playing in gameplay')
    saved = get(CASE / 'saved-selection.json')
    require(saved['mode'] == 'custom' and saved['explicit'] is True, 'Native choice was not persisted')
    preparation = get(CASE / 'alternate-preparation.json')
    require(preparation['success'] and preparation['after_native_default_resolved'] and preparation['source_bytes_changed'] is False
            and preparation['additional_audio_generated'] is False and preparation['event'] == AFTER_SOUND, 'Wrong alternate fixture setup')
    provenance = get(CASE / 'fixture-provenance.json')
    before = get(CLIENT / 'before-switch.json')
    require(provenance['recordings_license'] == 'CC0-1.0' and provenance['private_recordings_used'] is False
            and provenance['private_pack_copied'] is False and provenance['audio_in_evidence'] is True
            and provenance['source_fixture_audio_in_evidence'] is False
            and provenance['legacy_fixture_sha256'] == before['localPackSha256']
            and provenance['alternate_source_sha256'] == preparation['source_audio_sha256'], 'Approved original fixture provenance missing')
    for name in ('server-ready', 'server-finished'):
        record = get(CASE / 'server' / (name + '.json')); identity(record, server=True)
        require(record.get('success') is True and record['jarSha256'] == JAR_SHA, 'Wrong dedicated server identity/completion')
    dependencies = {d['id']: d for d in runtime['dependencies']}
    require(dependencies['cobblemon']['version'] == '1.8.4+1.21.1'
            and dependencies['cobblemon']['sha256'] == '89306baca7b4332fc4dcc448507b45ca0133254c70f77990a63c500ed9a7b863'
            and dependencies['kotlinforforge']['version'] == '5.13.0'
            and dependencies['kotlinforforge']['sha256'] == '1aa52c3e992d8ee4d1b9e9bdb0c62bf7ad03845195136d63f312ade6f30809de', 'Exact approved dependency changed')
    capture_verified = True
except Exception as error:
    problems.append(str(error))

# Classifier failure must not erase safe original diagnostic PCM. Its media
# eligibility relies on the exact trace/provenance and bounded original bytes;
# runtime success still requires every waveform and control assertion above.
if capture.exists() and not capture_verified:
    try:
        identity(trace)
        provenance = get(CASE / 'fixture-provenance.json')
        require(analysis.get('safe_cc0_capture') is True and analysis.get('source_commit') == SOURCE
                and analysis.get('harness_commit') == COMMIT and analysis.get('run_id') == RUN
                and analysis.get('jar_sha256') == JAR_SHA and analysis['captured_file'] == str(capture.relative_to(ROOT))
                and digest(capture) == analysis['captured_sha256'] and capture.stat().st_size == analysis['captured_bytes'] <= 3000000
                and trace['success'] and trace['wrongMusic'] == trace['nonMusicSources'] == trace['overlaps'] == 0
                and provenance['recordings_license'] == 'CC0-1.0' and provenance['private_recordings_used'] is False,
                'Unverified diagnostic media')
        import hashlib
        pcm, _ = wav_data(capture.read_bytes())
        require(hashlib.sha256(pcm).hexdigest() == analysis['captured_pcm_sha256'] and 3.0 <= len(pcm) / 192000 <= 15,
                'Diagnostic PCM changed or exceeds its bound')
        capture_verified = True
    except Exception as error:
        problems.append(str(error))

# The already passed original default PCM is retained by exact path/size/hash;
# its presence does not mean the default/control case is run again.
prior_capture = OUT / ('reused-pcm-output-' + BASE_RUN) / 'build/ci/pcm-output/mixed-output.wav'
prior_capture_verified = False
try:
    require(digest(prior_capture) == PRIOR_PCM_SHA and prior_capture.stat().st_size == 970796, 'Retained default PCM changed')
    prior_capture_verified = True
except Exception as error:
    problems.append(str(error))

# Only the explicitly requested bounded, verified original CC0 mixer capture
# is added to the evidence allowlist. Source tracks and full-session audio stay
# excluded, together with all private media, worlds, executables and secrets.
forbidden = {'.mp3', '.ogg', '.wav', '.pcm', '.flac', '.m4a', '.zip', '.7z', '.rar', '.exe', '.dll', '.so', '.dylib',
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
        allowed_capture = (path == capture and capture_verified) or (path == prior_capture and prior_capture_verified)
        if path.suffix.lower() in forbidden and not allowed_capture or path.suffix.lower() == '.jar' and (path != jar or not jar_verified):
            privacy.append('Unexpected media/archive/executable/world payload: ' + str(path.relative_to(ROOT)))
        if path.suffix.lower() in {'.json', '.jsonl', '.log', '.txt', '.xml', '.md', '.html', '.js', '.conf'}:
            if any(pattern.search(path.read_text(errors='replace')) for pattern in secrets): privacy.append('Possible credential material: ' + str(path.relative_to(ROOT)))
problems += privacy
if os.environ.get('GITHUB_OUTPUT'):
    with open(os.environ['GITHUB_OUTPUT'], 'a') as output: output.write('upload_safe=' + ('false' if privacy else 'true') + '\n')
index = {'artifact_name': ARTIFACT, 'source_commit': SOURCE, 'harness_commit': COMMIT, 'run_id': RUN, 'run_attempt': ATTEMPT,
         'run_url': RUN_URL, 'runtime_success': not problems, 'tested_jar': tested, 'captures': captures,
         'new_capture_count': new_count, 'reused_capture_count': sum(c['status'] == 'captured' and c['reused_from_prior_run'] for c in captures),
         'mixed_pcm': analysis, 'captured_pcm_verified': capture_verified, 'retained_pcm_verified': prior_capture_verified, 'prior_evidence_reused_from_run': BASE_RUN,
         'dependencies': runtime.get('dependencies', []), 'server_timing': get(CASE / 'server/server-finished.json'),
         'production_rebuilt': False, 'candidate_unit_tests_executed_this_run': 0,
         'privacy_scope_files_checked': checked, 'upload_scope_safe': not privacy, 'problems': problems,
         'historical_visual_limits': reused.get('historical_visual_limits', []),
         'limitations': runtime.get('limitations', ['Runtime incomplete; no mixed-output proof.']),
         'headless_checks': [{'scenario': 'Actual before/after waveform identity across native preset switch; source-state handoff review', 'screenshot': None,
                             'evidence': 'pcm-switch/switch-output.wav, pcm-switch/pcm-analysis.json, pcm-switch/client/sound-observations.json'},
                            {'scenario': 'Native bundled backend, exact candidate/dependencies and prior evidence retention', 'screenshot': None,
                             'evidence': 'pcm-switch/backend-preflight.json, archive-audit.json, reused-pcm-switch.json'}]}
write(OUT / 'evidence-index.json', index)
lines = ['# Exact beta.5 native preset switch — actual mixed PCM', '', f'- Run: [{RUN}, attempt {ATTEMPT}]({RUN_URL})',
         f'- Artifact: `{ARTIFACT}`', f'- Product: `{SOURCE}`; executed observer: `{COMMIT}`',
         f'- Unchanged `{JAR_NAME}`, {JAR_BYTES} bytes, SHA-256 `{JAR_SHA}`', '- Verified: `' + str(not problems) + '`', '',
         'One ordinary native Escape → Mods → Reactive search → CRMP → Config → Custom JSON click → Done/Escape return. The initial automatic local preset uses the existing approved 374 Hz pewter fixture. The selected Custom JSON alternate uses the existing approved 880 Hz Ogg through an explicit resource event alias. No Standalone fallback is selected, no battle is created, and no production playback setter is called by the observer.', '',
         '## Original evidence', '',
         '- [Original contiguous switch PCM](pcm-switch/switch-output.wav), [hosted waveform analysis](pcm-switch/pcm-analysis.json), and [actual source/input/boundary trace](pcm-switch/client/sound-observations.json): **no screenshot**. Before/after one-second waveform windows identify distinct intended audio. Continuous source observations reject overlap, stale, vanilla, menu and fallback channels after arming.',
         '- [Before](pcm-switch/client/screenshots/before-switch.png), [native control](pcm-switch/client/screenshots/switch-control.png), and [gameplay afterward](pcm-switch/client/screenshots/after-switch.png) are unmodified completed-frame captures with paired exact-JAR/run/context JSON. These images do not prove sound.',
         '- All 100 earlier original PNGs and the original successful default-only PCM remain byte-for-byte retained with their actual run/candidate scopes.', '',
         '## Scope', '',
         'The existing bundled Wave File Writer captures actual final mixer output; the exact product JAR and decoder remain unchanged. Only non-music effects are fixture-muted. The new PCM is one bounded contiguous original range, with standard WAVE framing only. Source audio, private media, full startup audio, worlds and dependency binaries are excluded. The only two permitted WAVs are this requested switch segment and the exact previously passed original default segment.', '',
         'The earlier default/mute/vanilla, GUI-size, battle, portal and rejoin matrices were not rerun. Physical speakers, subjective listening and private Unyielding soundtrack/full-pack parity remain unverified.', '', '## Limits', '']
lines += ['- ' + item for item in index['limitations'] + index['historical_visual_limits']]
if problems: lines += ['', '## Problems', ''] + ['- ' + item for item in problems]
(OUT / 'EVIDENCE.md').write_text('\n'.join(lines) + '\n')
if os.environ.get('GITHUB_STEP_SUMMARY'):
    with open(os.environ['GITHUB_STEP_SUMMARY'], 'a') as output:
        output.write(f'\n## Exact beta.5 native switch PCM\n\nRun {RUN}; product `{SOURCE}`; observer `{COMMIT}`. '
                     f'Passed: {not problems}. One bounded original mixed PCM segment; {new_count} new and {index["reused_capture_count"]} retained original PNGs. '
                     'Software mixer output proof, not physical audio or private soundtrack parity.\n')
if problems: raise SystemExit('Native-switch evidence incomplete: ' + '; '.join(problems))
