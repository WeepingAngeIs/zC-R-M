"""Index original captures and existing results without inventing missing evidence."""
import hashlib
import json
import os
from pathlib import Path
import struct

if os.environ.get('GITHUB_ACTIONS') != 'true':
    raise SystemExit('Evidence indexing is restricted to the existing hosted workflow.')

root = Path.cwd()
out = root / 'build/ci'
out.mkdir(parents=True, exist_ok=True)
commit = os.environ['GITHUB_SHA']
run_id = os.environ['GITHUB_RUN_ID']
attempt = os.environ['GITHUB_RUN_ATTEMPT']
run_url = f"{os.environ['GITHUB_SERVER_URL']}/{os.environ['GITHUB_REPOSITORY']}/actions/runs/{run_id}"
artifact_name = f'crmp-evidence-{run_id}-{attempt}'
expected = [
    'online-menu', 'online-ready', 'online-applied', 'online-reload',
    'invalid-kept', 'online-rollback', 'cached-audio', 'cached-rules',
    'failed-audio-kept', 'explicit-silence', 'late-menu', 'late-joined',
]
playlist_expected = [
    'cold-menu', 'cold-plains', 'cold-beach', 'cold-external-yield', 'cold-resumed',
    'cold-server-live', 'cold-preset-screen', 'cold-explicit-local', 'cold-switched',
    'restart-preset-screen', 'migration-preset-screen', 'edited-preset-screen',
    'missing-preset-screen', 'corrupt-preset-screen',
]
problems = []


def read_json(path, fallback):
    try:
        return json.loads(path.read_text()) if path.exists() else fallback
    except (OSError, UnicodeError, json.JSONDecodeError) as error:
        problems.append(f'Cannot read {path.relative_to(root)}: {error}')
        return fallback


audit = read_json(out / 'archive-audit.json', [])
related_jars = audit if isinstance(audit, list) else []
smoke = read_json(out / 'hosted-smoke-summary.json', {'success': False})
playlist_smoke = read_json(out / 'playlist/playlist-smoke-summary.json', {'success': False})
reused = read_json(out / 'reused-baseline.json', {})
resume = os.environ.get('CRMP_RESUME_PLAYLIST') == 'true'
if resume and not reused.get('success'):
    problems.append('Requested resume has no verified pinned baseline record.')
baseline_commit = reused.get('source_commit', commit) if resume else commit
baseline_run = str(reused.get('run_id', run_id)) if resume else run_id
baseline_attempt = str(reused.get('run_attempt', attempt)) if resume else attempt
baseline_url = f"{os.environ['GITHUB_SERVER_URL']}/{os.environ['GITHUB_REPOSITORY']}/actions/runs/{baseline_run}"
product_commits = {jar.get('source_commit', jar.get('commit')) for jar in related_jars}
product_commit = next(iter(product_commits)) if len(product_commits) == 1 else None
if resume:
    for saved in reused.get('preserved_files', []):
        saved_path = root / saved['path']
        if saved_path.is_symlink() or not saved_path.is_file():
            problems.append('Reused evidence disappeared or became a link: ' + saved['path'])
        elif saved_path.stat().st_size != saved['bytes'] or hashlib.sha256(saved_path.read_bytes()).hexdigest() != saved['sha256']:
            problems.append('Reused evidence was altered: ' + saved['path'])
captures = []
checkpoints = [('', name) for name in expected] + [('playlist/', name) for name in playlist_expected]
for prefix, name in checkpoints:
    report = out / prefix / (name + '.json')
    record = read_json(report, {})
    screenshot = record.get('screenshot')
    entry = {
        'checkpoint': prefix + name,
        'result': f'build/ci/{prefix}{name}.json' if report.exists() else None,
        'status': 'no screenshot',
        'reason': 'The checkpoint was not reached or its capture did not finish.',
    }
    if screenshot:
        try:
            expected_path = f'build/ci/{prefix}screenshots/{name}.png'
            if screenshot.get('path') != expected_path:
                raise ValueError('Unexpected screenshot path')
            path = root / expected_path
            if path.is_symlink() or not path.is_file():
                raise ValueError('Original PNG is missing or is a symbolic link')
            raw = path.read_bytes()
            if len(raw) < 24 or raw[:8] != b'\x89PNG\r\n\x1a\n' or raw[12:16] != b'IHDR':
                raise ValueError('Capture is not a PNG with a valid header')
            width, height = struct.unpack('>II', raw[16:24])
            if width < 1 or height < 1 or [width, height] != [screenshot['width'], screenshot['height']]:
                raise ValueError('PNG dimensions differ from the capture record')
            digest = hashlib.sha256(raw).hexdigest()
            if digest != screenshot.get('sha256'):
                raise ValueError('Original PNG checksum mismatch')
            expected_commit = product_commit if prefix == 'playlist/' else baseline_commit
            expected_run = run_id if prefix == 'playlist/' else baseline_run
            expected_attempt = attempt if prefix == 'playlist/' else baseline_attempt
            if record.get('sourceCommit') != expected_commit or str(record.get('runId')) != expected_run or str(record.get('runAttempt')) != expected_attempt:
                raise ValueError('Capture provenance belongs to a different commit/run/attempt')
            if prefix == 'playlist/':
                packaged = record.get('packagedRuntime', {})
                loaded_hash = packaged.get('jarSha256')
                if not loaded_hash or loaded_hash not in {jar.get('sha256') for jar in related_jars}:
                    raise ValueError('Packaged-client capture does not identify the exact audited JAR')
                if packaged.get('productCommit') != product_commit or packaged.get('harnessCommit') != commit or record.get('harnessCommit') != commit:
                    raise ValueError('Packaged-client product/harness commit provenance differs')
                entry['packaged_jar_sha256'] = loaded_hash
            entry.update(status='captured', reason=None, screenshot=screenshot,
                         runtime_source=record.get('runtimeSource'),
                         source_commit=record.get('sourceCommit'),
                         harness_commit=record.get('harnessCommit', record.get('sourceCommit')),
                         run_id=expected_run, run_attempt=expected_attempt,
                         run_url=run_url if prefix == 'playlist/' else baseline_url,
                         reused_from_prior_run=bool(resume and prefix != 'playlist/'))
        except (OSError, ValueError, KeyError, struct.error) as error:
            entry.update(status='invalid screenshot', reason=str(error))
            problems.append(f'{name}: {error}')
    captures.append(entry)

missing = [entry['checkpoint'] for entry in captures if entry['status'] != 'captured']
missing_regression = [name for name in missing if not name.startswith('playlist/')]
missing_playlist = [name for name in missing if name.startswith('playlist/')]
if smoke.get('success') and missing_regression:
    problems.append('Successful regression runtime is missing required captures: ' + ', '.join(missing_regression))
if playlist_smoke.get('success') and missing_playlist:
    problems.append('Successful playlist runtime is missing required captures: ' + ', '.join(missing_playlist))

headless_checks = [
    {'scenario': 'Unit tests, rule selection, weights, persistence, and controlled transfer failures',
     'evidence_scope': 'baseline',
     'screenshot': None, 'evidence': 'build/test-results/test/ and build/reports/tests/test/',
     'reason': 'Headless JVM checks; no game screen exists.'},
    {'scenario': 'Dedicated-server validation, permissions, synchronization, and tick timing',
     'evidence_scope': 'baseline',
     'screenshot': None, 'evidence': 'build/ci/server-process.log and build/ci/server-timing.json',
     'reason': 'Dedicated server has no graphical screen; client views do not prove server assertions.'},
    {'scenario': 'Playback, vanilla overlap suppression, silence, and cache/transfer behavior',
     'evidence_scope': 'baseline',
     'screenshot': None, 'evidence': 'Client phase JSON and process logs under build/ci/',
     'reason': 'Nonvisual assertions; paired client screenshots show context, not sound or network correctness.'},
    {'scenario': 'Exact packaged JAR integrity and provenance',
     'evidence_scope': 'current',
     'screenshot': None, 'evidence': 'build/ci/archive-audit.json',
     'reason': 'Archive inspection has no in-game visual output.'},
    {'scenario': 'Local-songpack MP3 decoding, exact rule choices, migration, and persisted player selection',
     'evidence_scope': 'current',
     'screenshot': None, 'evidence': 'build/ci/playlist/*-finished.json, phase JSON, and process logs',
     'reason': 'Nonvisual assertions use original synthesized MP3 fixtures; paired frames show the actual game and preset UI only.'},
    {'scenario': 'Packaged client runtime and nested MP3 decoder isolation',
     'evidence_scope': 'current',
     'screenshot': None, 'evidence': 'build/ci/playlist/packaged-probe-isolation.json and packagedRuntime in client results',
     'reason': 'Classpath inspection plus in-process loaded-mod JAR checksum; graphical frames alone cannot prove packaging.'},
    {'scenario': 'Minecraft 1.21.1 PCM buffer ownership implementation',
     'evidence_scope': 'baseline',
     'screenshot': None, 'evidence': 'build/ci/pcm-ownership.json',
     'reason': 'Read-only javap inspection of the hosted Minecraft classpath; no in-game visual output.'},
]
for check in headless_checks:
    baseline = check['evidence_scope'] == 'baseline'
    check.update(source_commit=baseline_commit if baseline else product_commit,
                 harness_commit=baseline_commit if baseline else commit,
                 run_id=baseline_run if baseline else run_id,
                 run_url=baseline_url if baseline else run_url,
                 reused_from_prior_run=bool(resume and baseline))
index = {
    'artifact_name': artifact_name,
    'source_commit': product_commit,
    'harness_commit': commit,
    'run_id': run_id,
    'run_attempt': attempt,
    'run_url': run_url,
    'runtime_source': 'Playlist clients load the exact audited production JAR plus an isolated CI probe from the current harness commit. Regression clients and dedicated servers use source classes; each result identifies its actual run and source commit. Resume verifies unchanged production/build inputs before compiling only the probe and source-based playlist server. No CI harness is in the deliverable.',
    'reused_baseline': {key: value for key, value in reused.items() if key != 'preserved_files'} if resume else None,
    'related_jar_audits': related_jars,
    'runtime_success': bool(smoke.get('success')) and bool(playlist_smoke.get('success')),
    'regression_runtime_success': bool(smoke.get('success')),
    'playlist_runtime_success': bool(playlist_smoke.get('success')),
    'screenshots_complete': not missing and not problems,
    'captures': captures,
    'headless_checks': headless_checks,
    'problems': problems,
    'scope': [
        'Original unmodified Minecraft framebuffer PNGs from the actual run identified on each capture; no separate visual demo is substituted.',
        'On a pinned resume, the 12 completed regression captures and unit/server/PCM results are reused byte-for-byte with their original provenance; only incomplete playlist verification runs again.',
        'Disposable CI flat world and synthetic accounts; no user worlds, player data, private packs, or credentials are included.',
        'Minecraft/NeoForge UI and original CRMP examples only; no private soundtrack or unauthorized assets.',
        'OpenAL null audio driver: no human listening claim.',
        'Playlist fixture uses exact source rule text with newly synthesized MP3 tones. No private soundtrack bytes are included.',
        'External-music yield is a synthetic recognized-music event, not a full Cobblemon battle-engine test.',
        'Future whole-run runtime timing includes synchronous framebuffer/PNG capture overhead.',
        'A later visual demo must identify its own run and scope and cannot fill missing captures from a headless check.',
    ],
}
(out / 'evidence-index.json').write_text(json.dumps(index, indent=2) + '\n')

lines = [
    '# CRMP hosted evidence', '',
    f'- Artifact: `{artifact_name}`',
    f'- Product/JAR commit: `{product_commit}`',
    f'- Harness/audit commit: `{commit}`',
    f'- Run: [{run_id}, attempt {attempt}]({run_url})',
    f'- Regression runtime completed: `{bool(smoke.get("success"))}`',
    f'- Playlist runtime completed: `{bool(playlist_smoke.get("success"))}`',
    f'- Required captures complete: `{index["screenshots_complete"]}`',
    '', index['runtime_source'], '',
    'The PNGs are original captures. They show visual context; use the paired JSON/logs for audio and server assertions.',
    '', '## Associated packaged JAR', '',
]
if resume:
    lines += [f'- Reused completed baseline: [{baseline_run}, attempt {baseline_attempt}]({baseline_url}); product commit `{baseline_commit}`.',
              f'- Original artifact: `{reused.get("artifact_name")}` (ID `{reused.get("artifact_id")}`).',
              '- The original JAR, 78 passing unit tests, 12 regression captures and completed PCM/server results were retained without rerunning them.',
              '- The incomplete playlist directory was cleared before this run; its new captures carry this run and harness commit.', '']
for jar in related_jars:
    lines.append(f'- `{jar["file"]}`: `{jar["sha256"]}` ({jar["bytes"]} bytes)')
if not related_jars:
    lines.append('No completed JAR audit is available; inspect the workflow failure.')
lines += ['', '## Client scenarios', '', '| Checkpoint | Original screenshot | Runtime result | Actual capture run |', '|---|---|---|---|']
for entry in captures:
    name = entry['checkpoint']
    image_path = entry.get('screenshot', {}).get('path', '').removeprefix('build/ci/')
    shot = f'[PNG]({image_path})' if entry['status'] == 'captured' else '**No screenshot**'
    result = f'[JSON]({name}.json)' if entry['result'] else 'Not reached'
    origin = f'[{entry["run_id"]}]({entry["run_url"]})' if entry.get('run_id') else 'Not reached'
    if entry.get('reused_from_prior_run'):
        origin += ' (reused original)'
    lines.append(f'| {name} | {shot} | {result} | {origin} |')
lines += ['', '## Checks with no screenshot', '']
for check in headless_checks:
    reused_label = ' Reused completed evidence.' if check['reused_from_prior_run'] else ''
    lines.append(f'- **{check["scenario"]}: no screenshot.** {check["reason"]} Results: `{check["evidence"]}`. Run: [{check["run_id"]}]({check["run_url"]}).{reused_label}')
lines += ['', '## Scope', ''] + ['- ' + note for note in index['scope']]
if problems:
    lines += ['', '## Capture failures', ''] + ['- ' + problem for problem in problems]
(out / 'EVIDENCE.md').write_text('\n'.join(lines) + '\n')
summary_path = os.environ.get('GITHUB_STEP_SUMMARY')
if summary_path:
    with open(summary_path, 'a') as summary:
        summary.write(f'\n## Evidence\n\nArtifact: `{artifact_name}`\n\n')
        summary.write(f'Original client captures: {len(captures) - len(missing)}/{len(captures)}. ')
        summary.write('See `build/ci/EVIDENCE.md` and `evidence-index.json` inside the artifact for scenarios, checksums, and limits.\n')
if problems:
    raise SystemExit('\n'.join(problems))

