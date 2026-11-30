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
captures = []
for name in expected:
    report = out / (name + '.json')
    record = read_json(report, {})
    screenshot = record.get('screenshot')
    entry = {
        'checkpoint': name,
        'result': f'build/ci/{name}.json' if report.exists() else None,
        'status': 'no screenshot',
        'reason': 'The checkpoint was not reached or its capture did not finish.',
    }
    if screenshot:
        try:
            expected_path = f'build/ci/screenshots/{name}.png'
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
            if record.get('sourceCommit') != commit or record.get('runId') != run_id or record.get('runAttempt') != attempt:
                raise ValueError('Capture provenance belongs to a different commit/run/attempt')
            entry.update(status='captured', reason=None, screenshot=screenshot)
        except (OSError, ValueError, KeyError, struct.error) as error:
            entry.update(status='invalid screenshot', reason=str(error))
            problems.append(f'{name}: {error}')
    captures.append(entry)

missing = [entry['checkpoint'] for entry in captures if entry['status'] != 'captured']
if smoke.get('success') and missing:
    problems.append('Successful runtime is missing required captures: ' + ', '.join(missing))

headless_checks = [
    {'scenario': 'Unit tests, rule selection, weights, persistence, and controlled transfer failures',
     'screenshot': None, 'evidence': 'build/test-results/test/ and build/reports/tests/test/',
     'reason': 'Headless JVM checks; no game screen exists.'},
    {'scenario': 'Dedicated-server validation, permissions, synchronization, and tick timing',
     'screenshot': None, 'evidence': 'build/ci/server-process.log and build/ci/server-timing.json',
     'reason': 'Dedicated server has no graphical screen; client views do not prove server assertions.'},
    {'scenario': 'Playback, vanilla overlap suppression, silence, and cache/transfer behavior',
     'screenshot': None, 'evidence': 'Client phase JSON and process logs under build/ci/',
     'reason': 'Nonvisual assertions; paired client screenshots show context, not sound or network correctness.'},
    {'scenario': 'Exact packaged JAR integrity and provenance',
     'screenshot': None, 'evidence': 'build/ci/archive-audit.json',
     'reason': 'Archive inspection has no in-game visual output.'},
]
index = {
    'artifact_name': artifact_name,
    'source_commit': commit,
    'run_id': run_id,
    'run_attempt': attempt,
    'run_url': run_url,
    'runtime_source': 'NeoForge development launches from this commit; CI harness excluded from the related packaged JAR.',
    'related_jar_audits': related_jars,
    'runtime_success': bool(smoke.get('success')),
    'screenshots_complete': not missing and not problems,
    'captures': captures,
    'headless_checks': headless_checks,
    'problems': problems,
    'scope': [
        'Original unmodified Minecraft framebuffer PNGs from this same hosted runtime, not a separate visual demo.',
        'Disposable CI flat world and synthetic accounts; no user worlds, player data, private packs, or credentials are included.',
        'Minecraft/NeoForge UI and original CRMP examples only; no private soundtrack or unauthorized assets.',
        'OpenAL null audio driver: no human listening claim.',
        'Future whole-run runtime timing includes synchronous framebuffer/PNG capture overhead.',
        'A later visual demo must identify its own run and scope and cannot fill missing captures from this run.',
    ],
}
(out / 'evidence-index.json').write_text(json.dumps(index, indent=2) + '\n')

lines = [
    '# CRMP hosted evidence', '',
    f'- Artifact: `{artifact_name}`',
    f'- Commit: `{commit}`',
    f'- Run: [{run_id}, attempt {attempt}]({run_url})',
    f'- Runtime completed: `{bool(smoke.get("success"))}`',
    f'- Required captures complete: `{index["screenshots_complete"]}`',
    '', index['runtime_source'], '',
    'The PNGs are original captures. They show visual context; use the paired JSON/logs for audio and server assertions.',
    '', '## Associated packaged JAR', '',
]
for jar in related_jars:
    lines.append(f'- `{jar["file"]}`: `{jar["sha256"]}` ({jar["bytes"]} bytes)')
if not related_jars:
    lines.append('No completed JAR audit is available; inspect the workflow failure.')
lines += ['', '## Client scenarios', '', '| Checkpoint | Original screenshot | Runtime result |', '|---|---|---|']
for entry in captures:
    name = entry['checkpoint']
    shot = f'[PNG](screenshots/{name}.png)' if entry['status'] == 'captured' else '**No screenshot**'
    result = f'[JSON]({name}.json)' if entry['result'] else 'Not reached'
    lines.append(f'| {name} | {shot} | {result} |')
lines += ['', '## Checks with no screenshot', '']
for check in headless_checks:
    lines.append(f'- **{check["scenario"]}: no screenshot.** {check["reason"]} Results: `{check["evidence"]}`.')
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
