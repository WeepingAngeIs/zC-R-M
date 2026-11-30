"""Real Minecraft dedicated/client smoke, only on GitHub Actions disposable VMs."""
import hashlib
import io
import json
import os
from pathlib import Path
import signal
import socket
import struct
import subprocess
import time
import zipfile

if os.environ.get('GITHUB_ACTIONS') != 'true':
    raise SystemExit('This task is restricted to free hosted GitHub Actions; no local test run.')

ROOT = Path.cwd()
OUT = ROOT / 'build' / 'ci'
OUT.mkdir(parents=True, exist_ok=True)
SERVER = ROOT / 'run' / 'ci-server'
SERVER.mkdir(parents=True, exist_ok=True)
PASSWORD = 'disposable-crmp-ci-only'
(SERVER / 'eula.txt').write_text('eula=true\n')
(SERVER / 'server.properties').write_text('\n'.join([
    'online-mode=false', 'server-ip=127.0.0.1', 'server-port=25565',
    'enable-rcon=true', 'rcon.port=25575', 'rcon.password=' + PASSWORD,
    'view-distance=2', 'simulation-distance=2', 'spawn-protection=0',
    'level-type=minecraft:flat', 'generate-structures=false', 'max-players=3',
    'difficulty=peaceful', 'sync-chunk-writes=false', 'max-tick-time=120000',
]) + '\n')
presets = SERVER / 'config' / 'crmp' / 'presets'
presets.mkdir(parents=True, exist_ok=True)
base = json.loads((ROOT / 'src/main/resources/presets/cobblemon.json').read_text())
for filename, name, revision in [('smoke_live.json', 'CI live revision', 101), ('smoke_late.json', 'CI late revision', 202)]:
    profile = json.loads(json.dumps(base))
    profile.update(name=name, revision=revision)
    (presets / filename).write_text(json.dumps(profile, indent=2))
(presets / 'smoke_invalid.json').write_text('{"schemaVersion": 999, "tracks": "invalid"}')
for dirname in ['ci-client', 'ci-late-client']:
    client = ROOT / 'run' / dirname
    client.mkdir(parents=True, exist_ok=True)
    (client / 'options.txt').write_text('\n'.join([
        'onboardAccessibility:false', 'skipMultiplayerWarning:true', 'pauseOnLostFocus:false',
        'renderDistance:2', 'simulationDistance:2', 'maxFps:60', 'graphicsMode:0',
        'soundCategory_master:1.0', 'soundCategory_music:1.0', 'tutorialStep:none',
    ]) + '\n')

# Seed an exact verified original-audio archive to exercise the production cache,
# decoder and real resource reload without publishing an audio fixture or relying
# on an external host. A later candidate deliberately misses cache and exercises
# real HTTPS failure against this repository's README.
zip_buffer = io.BytesIO()
with zipfile.ZipFile(zip_buffer, 'w', compression=zipfile.ZIP_STORED) as archive:
    archive.writestr('assets/crmp_custom/sounds.json', json.dumps({
        'ci': {'sounds': [{'name': 'crmp_custom:ci', 'stream': True}]}}))
    archive.writestr('assets/crmp_custom/sounds/ci.ogg',
                     (ROOT / 'build/generated/audio/assets/crmp/sounds/explore.ogg').read_bytes())
audio_bytes = zip_buffer.getvalue()
audio_hash = hashlib.sha256(audio_bytes).hexdigest()
audio_url = 'https://raw.githubusercontent.com/WeepingAngeIs/zC-R-M/' + os.environ['GITHUB_SHA'] + '/README.md'
manifest = {'url': audio_url, 'sha256': audio_hash, 'bytes': len(audio_bytes)}
for dirname in ['ci-client', 'ci-late-client']:
    cache = ROOT / 'run' / dirname / 'crmp-cache/audio-v1'
    cache.mkdir(parents=True, exist_ok=True)
    (cache / (audio_hash + '.zip')).write_bytes(audio_bytes)
policy = SERVER / 'config/crmp/allowed-audio-hosts.json'
policy.write_text(json.dumps({'allowedAudioHosts': ['raw.githubusercontent.com']}))
cached = json.loads(json.dumps(base))
cached['audio'] = manifest
for track in cached['tracks'].values():
    track['sound'] = 'crmp_custom:ci'
for filename, name in [('smoke_audio.json', 'CI cached audio'),
                       ('smoke_rules.json', 'CI cached rules'),
                       ('smoke_late.json', 'CI late revision')]:
    profile = json.loads(json.dumps(cached))
    profile['name'] = name
    if filename == 'smoke_rules.json':
        profile['settings']['masterVolume'] = .5
    (presets / filename).write_text(json.dumps(profile, indent=2))
failed = json.loads(json.dumps(cached))
failed['name'] = 'CI failed audio'
failed['audio'] = {'url': audio_url, 'sha256': '0' * 64, 'bytes': 1}
(presets / 'smoke_failed_audio.json').write_text(json.dumps(failed, indent=2))
silence = json.loads(json.dumps(cached))
silence['name'] = 'CI silence'
silence['rules'].insert(0, {'id': 'ci_silence', 'priority': 5000, 'enabled': True,
    'match': {'screen': 'world'}, 'silence': True, 'force': True,
    'fadeTicks': 0, 'minPlayTicks': 0, 'songs': []})
(presets / 'smoke_silence.json').write_text(json.dumps(silence, indent=2))
(OUT / 'audio-cache-fixture.json').write_text(json.dumps({'sha256': audio_hash,
    'bytes': len(audio_bytes), 'origin': 'CI-generated original example Ogg; seeded cache',
    'network_success_claimed': False}, indent=2))


def recv_exact(stream, n):
    result = b''
    while len(result) < n:
        chunk = stream.recv(n - len(result))
        if not chunk:
            raise RuntimeError('RCON closed')
        result += chunk
    return result


def rcon(command):
    with socket.create_connection(('127.0.0.1', 25575), timeout=10) as stream:
        def exchange(kind, body):
            packet = struct.pack('<ii', 7, kind) + body.encode() + b'\0\0'
            stream.sendall(struct.pack('<i', len(packet)) + packet)
            size = struct.unpack('<i', recv_exact(stream, 4))[0]
            answer = recv_exact(stream, size)
            if struct.unpack('<i', answer[:4])[0] == -1:
                raise RuntimeError('RCON authentication failed')
            return answer[8:-2].decode(errors='replace')
        exchange(3, PASSWORD)
        result = exchange(2, command)
        print('RCON:', command, '=>', result, flush=True)
        return result


processes = []


def start(name, task, display=False):
    log = (OUT / (name + '-process.log')).open('w')
    command = ['gradle', '--no-daemon', task, '--stacktrace']
    if display:
        command = ['xvfb-run', '-a', '-s', '-screen 0 1024x768x24'] + command
    child = subprocess.Popen(command, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
    processes.append((child, log))
    return child


def wait_for(predicate, description, timeout=420):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        failure = OUT / 'failure.json'
        if failure.exists():
            raise RuntimeError(failure.read_text())
        if predicate():
            print('PASS:', description, flush=True)
            return
        time.sleep(1)
    raise TimeoutError(description)


def marker(name):
    return lambda: (OUT / (name + '.json')).exists()


def server_log():
    path = SERVER / 'logs' / 'latest.log'
    return path.read_text(errors='replace') if path.exists() else ''


success = False
try:
    server = start('server', 'runCiServer')
    wait_for(lambda: 'CRMP_READY' in server_log() and 'Done (' in server_log(), 'dedicated server loaded CRMP')
    rcon('crmp status')
    online = start('online', 'runCiClient', True)
    wait_for(marker('online-ready'), 'title playback, vanilla suppression, real login, non-admin denied')
    rcon('gamemode spectator CRMPSmokeOnline')
    rcon('tp CRMPSmokeOnline 0 100 0')
    rcon('time set noon')
    rcon('crmp apply smoke_live.json')
    wait_for(marker('online-applied'), 'valid revision applied to online client')
    wait_for(marker('online-reload'), 'real Minecraft resource reload resumes music')
    rcon('crmp apply smoke_invalid.json')
    wait_for(lambda: 'CRMP_REJECTED' in server_log(), 'invalid preset rejected by server', 60)
    (OUT / 'check-invalid').write_text('check')
    wait_for(marker('invalid-kept'), 'client retains last good revision')
    rcon('crmp rollback')
    wait_for(marker('online-rollback'), 'rollback synchronized to client')
    rcon('crmp apply smoke_audio.json')
    wait_for(marker('cached-audio'), 'cached original Ogg decoded, resource pack mounted, new sound played')
    rcon('crmp apply smoke_rules.json')
    wait_for(marker('cached-rules'), 'same-hash rule update skips download, decode and resource reload')
    rcon('crmp apply smoke_failed_audio.json')
    wait_for(marker('failed-audio-kept'), 'failed real HTTPS audio transfer keeps previous playable revision')
    rcon('crmp apply smoke_silence.json')
    wait_for(marker('explicit-silence'), 'deliberate silence stops music and still blocks vanilla')
    wait_for(marker('online-finished'), 'online client completed')
    online.wait(timeout=90)
    if online.returncode:
        raise RuntimeError('Online client process failed: ' + str(online.returncode))
    rcon('crmp apply smoke_late.json')
    wait_for(lambda: 'name=CI late revision' in server_log(), 'new revision stored before later login', 60)
    late = start('late', 'runCiLateClient', True)
    wait_for(marker('late-joined'), 'later client receives current server revision')
    wait_for(marker('late-finished'), 'later client completed')
    late.wait(timeout=90)
    if late.returncode:
        raise RuntimeError('Later client process failed: ' + str(late.returncode))
    rcon('stop')
    server.wait(timeout=90)
    if server.returncode:
        raise RuntimeError('Dedicated server process failed: ' + str(server.returncode))
    success = True
finally:
    (OUT / 'hosted-smoke-summary.json').write_text(json.dumps({
        'success': success, 'hosted': True, 'dedicated_server': True,
        'clients': ['CRMPSmokeOnline', 'CRMPSmokeLate'],
        'world': 'disposable CI flat world', 'audio_device': 'OpenAL null driver',
        'limitations': ['No human listening test', 'No Cobblemon full-modpack runtime in this test',
                        'Successful HTTPS body transfer tested with controlled transport; real cache/decoder/reload and HTTPS failure tested live'],
    }, indent=2))
    for process, logfile in reversed(processes):
        if process.poll() is None:
            os.killpg(process.pid, signal.SIGTERM)
            try:
                process.wait(timeout=15)
            except subprocess.TimeoutExpired:
                os.killpg(process.pid, signal.SIGKILL)
        logfile.close()
