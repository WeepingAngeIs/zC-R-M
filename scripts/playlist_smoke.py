"""Hosted client-entry-point checks using original MP3 fixtures, never private music."""
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import signal
import socket
import struct
import subprocess
import time
import zipfile

if os.environ.get('GITHUB_ACTIONS') != 'true':
    raise SystemExit('Playlist runtime tests run only in the existing free hosted workflow.')

ROOT = Path.cwd()
OUT = ROOT / 'build/ci/playlist'
GENERATED = ROOT / 'build/generated/playlist-fixture'
OUT.mkdir(parents=True, exist_ok=True)
GENERATED.mkdir(parents=True, exist_ok=True)
PACK_NAME = 'Cobblemon-Unyielding-ReactiveMusic-UwU-v4.zip'
YAML = ROOT / 'src/test/resources/legacy/unyielding-v4/ReactiveMusic.yaml'
FROZEN = ROOT / 'src/test/resources/legacy/beta1-client.json'
SERVER = ROOT / 'run/ci-playlist-server'
PASSWORD = 'disposable-playlist-fixture-only'
processes = []
success = False
case_results = []
deliverable = None
deliverable_sha256 = None
product_commit = None


def packaged_jar():
    jars = sorted((ROOT / 'build/libs').glob('*.jar'))
    if len(jars) != 1:
        raise RuntimeError('Expected exactly one production deliverable JAR: ' + str([p.name for p in jars]))
    jar = jars[0]
    digest = hashlib.sha256(jar.read_bytes()).hexdigest()
    with zipfile.ZipFile(jar) as archive:
        names = archive.namelist()
        if any('/probe/' in name or '/dev/' in name for name in names):
            raise RuntimeError('Production JAR contains a CI probe')
        if 'META-INF/jarjar/jlayer-1.0.1.jar' not in names:
            raise RuntimeError('Production JAR has no bundled JLayer decoder')
        manifest = archive.read('META-INF/MANIFEST.MF').decode('utf-8').replace('\r\n', '\n').replace('\n ', '')
        attributes = dict(line.split(': ', 1) for line in manifest.splitlines() if ': ' in line)
        source_commit = attributes.get('Build-Commit', '')
        if not re.fullmatch(r'[0-9a-f]{40}', source_commit):
            raise RuntimeError('Production JAR has no valid source commit in its manifest')
    resume_path = ROOT / 'build/ci/reused-baseline.json'
    if os.environ.get('CRMP_RESUME_PLAYLIST') == 'true':
        resume = json.loads(resume_path.read_text())
        if not resume.get('success') or resume.get('jar_sha256') != digest or resume.get('source_commit') != source_commit:
            raise RuntimeError('Resume JAR differs from the pinned, verified baseline')
    elif source_commit != os.environ.get('GITHUB_SHA'):
        raise RuntimeError('Normal workflow JAR source commit differs from this build')
    (OUT / 'packaged-runtime-input.json').write_text(json.dumps({
        'jar_file': jar.name, 'sha256': digest, 'bytes': jar.stat().st_size,
        'source_commit': source_commit, 'harness_commit': os.environ.get('GITHUB_SHA'),
        'run_id': os.environ.get('GITHUB_RUN_ID'),
        'runtime': 'Production mod JAR plus a separate hosted-only probe source set',
        'main_source_output_on_runtime_classpath': False,
        'external_jlayer_on_runtime_classpath': False,
    }, indent=2) + '\n')
    return jar, digest, source_commit


def fixture():
    source = YAML.read_text(encoding='utf-8')
    aliases = sorted(set(re.findall(r'^\s+- "([a-z0-9_]+)"\s*$', source, re.MULTILINE)))
    entries = len(re.findall(r'^  - events:', source, re.MULTILINE))
    if len(aliases) != 32 or entries != 92:
        raise RuntimeError(f'Unexpected source mapping fixture: {len(aliases)} aliases/{entries} entries')
    recordings = {}
    for index, alias in enumerate(aliases):
        target = GENERATED / (alias + '.mp3')
        subprocess.run([
            'ffmpeg', '-nostdin', '-hide_banner', '-loglevel', 'error', '-y',
            '-f', 'lavfi', '-i', f'sine=frequency={165 + index * 11}:duration=8:sample_rate=44100',
            '-af', 'volume=0.12,afade=t=in:d=0.1,afade=t=out:st=7.8:d=0.2',
            '-ac', '2', '-codec:a', 'libmp3lame', '-b:a', '64k', '-map_metadata', '-1', str(target),
        ], check=True)
        recordings[alias] = target.read_bytes()

    def archive(corrupt=False):
        data = dict(recordings)
        if corrupt:
            # Hash-consistent archive; the production MP3 decoder must reject it.
            data['pewter'] = b'CRMP deliberately invalid MP3 fixture; no real audio.'
        manifest = {
            'name': 'Cobblemon Unyielding', 'version': '2.3.6',
            'track_count': len(data), 'entry_count': entries,
            'sha256': {alias + '.mp3': hashlib.sha256(raw).hexdigest() for alias, raw in data.items()},
        }
        buffer = io.BytesIO()
        with zipfile.ZipFile(buffer, 'w', compression=zipfile.ZIP_STORED) as pack:
            pack.writestr('ReactiveMusic.yaml', source)
            pack.writestr('MANIFEST.json', json.dumps(manifest, indent=2))
            pack.writestr('TRACK_ALIASES.txt', '\n'.join(alias + '.mp3 -> Original hosted CI sine tone' for alias in aliases) + '\n')
            for alias, raw in data.items():
                pack.writestr('music/' + alias + '.mp3', raw)
        return buffer.getvalue()

    valid = GENERATED / PACK_NAME
    corrupt = GENERATED / 'corrupt-mp3-fixture.zip'
    valid.write_bytes(archive())
    corrupt.write_bytes(archive(True))
    provenance = {
        'fixture': 'Original sine waves generated by this hosted workflow using FFmpeg',
        'recordings_license': 'CC0-1.0; newly synthesized test tones without samples or melodies',
        'private_recordings_used': False,
        'source_rule_fixture': str(YAML.relative_to(ROOT)),
        'source_rule_sha256': hashlib.sha256(YAML.read_bytes()).hexdigest(),
        'track_count': len(aliases), 'entry_count': entries,
        'track_aliases': aliases,
        'valid_fixture_sha256': hashlib.sha256(valid.read_bytes()).hexdigest(),
        'valid_fixture_bytes': valid.stat().st_size,
        'corrupt_fixture': 'Valid ZIP and hash manifest containing a deliberately invalid pewter.mp3',
        'fixture_audio_uploaded': False,
        'note': 'The audit/evidence artifact contains results and screenshots, not these generated MP3 ZIPs.',
    }
    (OUT / 'fixture-provenance.json').write_text(json.dumps(provenance, indent=2) + '\n')
    return valid, corrupt


def client_dir(name, pack=None, client_json=None):
    directory = ROOT / 'run' / name
    directory.mkdir(parents=True, exist_ok=True)
    mods = directory / 'mods'
    mods.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(deliverable, mods / deliverable.name)
    (directory / 'options.txt').write_text('\n'.join([
        'onboardAccessibility:false', 'skipMultiplayerWarning:true', 'pauseOnLostFocus:false',
        'renderDistance:2', 'simulationDistance:2', 'maxFps:60', 'graphicsMode:0',
        'soundCategory_master:1.0', 'soundCategory_music:1.0', 'tutorialStep:none', 'guiScale:2',
    ]) + '\n')
    if pack:
        resources = directory / 'resourcepacks'
        resources.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(pack, resources / PACK_NAME)
    if client_json is not None:
        config = directory / 'config/crmp'
        config.mkdir(parents=True, exist_ok=True)
        (config / 'client.json').write_text(client_json)
    return directory


def recv_exact(stream, size):
    data = b''
    while len(data) < size:
        chunk = stream.recv(size - len(data))
        if not chunk:
            raise RuntimeError('RCON closed')
        data += chunk
    return data


def rcon(command):
    with socket.create_connection(('127.0.0.1', 25575), timeout=10) as stream:
        def exchange(kind, body):
            packet = struct.pack('<ii', 17, kind) + body.encode() + b'\0\0'
            stream.sendall(struct.pack('<i', len(packet)) + packet)
            size = struct.unpack('<i', recv_exact(stream, 4))[0]
            answer = recv_exact(stream, size)
            if struct.unpack('<i', answer[:4])[0] == -1:
                raise RuntimeError('RCON authentication failed')
            return answer[8:-2].decode(errors='replace')
        exchange(3, PASSWORD)
        result = exchange(2, command)
        print('PLAYLIST RCON:', command, '=>', result, flush=True)
        return result


def start(name, task, mode=None, directory=None):
    logfile = (OUT / (name + '-process.log')).open('w')
    command = ['gradle', '--no-daemon', task, '--stacktrace']
    if mode:
        command += ['-PcrmpPlaylistMode=' + mode, '-PcrmpPlaylistDir=' + directory]
        command = ['xvfb-run', '-a', '-s', '-screen 0 1024x768x24'] + command
    environment = dict(os.environ, CRMP_PLAYLIST_JAR_SHA256=deliverable_sha256,
                       CRMP_PLAYLIST_JAR_SOURCE_COMMIT=product_commit)
    child = subprocess.Popen(command, stdout=logfile, stderr=subprocess.STDOUT, start_new_session=True, env=environment)
    processes.append((child, logfile))
    return child


def wait_for(predicate, description, timeout=420):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        failed = OUT / 'failure.json'
        if failed.exists():
            raise RuntimeError(failed.read_text())
        if predicate():
            print('PASS PLAYLIST:', description, flush=True)
            return
        time.sleep(1)
    raise TimeoutError(description)


def marker(name):
    return lambda: (OUT / (name + '.json')).exists()


def set_biome(biome):
    # Chunk generation after teleport is asynchronous; wait for the authorized
    # disposable test region rather than interpreting a failed fill as success.
    for _ in range(20):
        response = rcon('fillbiome -16 96 -16 16 112 16 ' + biome)
        if 'not loaded' not in response.lower():
            observed_success = re.match(r'^[1-9]\d* biome (?:entry/entries|entries|entry) set between ', response)
            if 'successfully' not in response.lower() and not observed_success:
                raise RuntimeError('Biome fixture command failed: ' + response)
            return
        time.sleep(1)
    raise TimeoutError('Disposable biome fixture region did not load')


def server_log():
    path = SERVER / 'logs/latest.log'
    return path.read_text(errors='replace') if path.exists() else ''


def finish_client(child, mode):
    wait_for(marker(mode + '-finished'), mode + ' entry-point probe completed')
    child.wait(timeout=90)
    if child.returncode:
        raise RuntimeError(mode + ' client failed: ' + str(child.returncode))
    result = json.loads((OUT / (mode + '-finished.json')).read_text())
    if not result.get('success'):
        raise RuntimeError(mode + ' did not report success')
    if result.get('packagedRuntime', {}).get('jarSha256') != deliverable_sha256:
        raise RuntimeError(mode + ' did not execute the exact production JAR')
    case_results.append({'mode': mode, 'success': True, 'result': mode + '-finished.json',
                         'packaged_jar_sha256': deliverable_sha256})


try:
    deliverable, deliverable_sha256, product_commit = packaged_jar()
    valid_pack, corrupt_pack = fixture()
    base = json.loads((ROOT / 'src/main/resources/presets/cobblemon.json').read_text())
    frozen = FROZEN.read_text()
    edited = json.loads(frozen)
    edited['name'] = 'CI deliberate custom preset'
    edited['settings']['masterVolume'] = 0.42
    cold_dir = client_dir('ci-playlist', valid_pack)
    migration_dir = client_dir('ci-playlist-migration', valid_pack, frozen)
    edited_dir = client_dir('ci-playlist-edited', valid_pack, json.dumps(edited, indent=2))
    client_dir('ci-playlist-missing')
    client_dir('ci-playlist-corrupt', corrupt_pack)
    unchanged = {str(d / 'config/crmp/client.json'): hashlib.sha256((d / 'config/crmp/client.json').read_bytes()).hexdigest()
                 for d in (migration_dir, edited_dir)}

    SERVER.mkdir(parents=True, exist_ok=True)
    (SERVER / 'eula.txt').write_text('eula=true\n')
    (SERVER / 'server.properties').write_text('\n'.join([
        'online-mode=false', 'server-ip=127.0.0.1', 'server-port=25565',
        'enable-rcon=true', 'rcon.port=25575', 'rcon.password=' + PASSWORD,
        'view-distance=2', 'simulation-distance=2', 'spawn-protection=0',
        'level-type=minecraft:flat', 'generate-structures=false', 'max-players=2',
        'difficulty=peaceful', 'sync-chunk-writes=false', 'max-tick-time=120000',
    ]) + '\n')
    presets = SERVER / 'config/crmp/presets'
    presets.mkdir(parents=True, exist_ok=True)
    configured = dict(base, name='CI playlist server revision', revision=101)
    (presets / 'playlist_live.json').write_text(json.dumps(configured, indent=2))

    server = start('server', 'runCiPlaylistServer')
    wait_for(lambda: 'CRMP_READY' in server_log() and 'Done (' in server_log(), 'new server starts at untouched revision zero')
    rcon('time set noon')
    rcon('gamerule doDaylightCycle false')
    rcon('weather clear')
    cold = start('cold', 'runCiPlaylist', 'cold', 'ci-playlist')
    wait_for(marker('cold-connected'), 'cold menu and actual dedicated connection')
    rcon('gamemode spectator CRMPPlaylist')
    rcon('forceload add -16 -16 16 16')
    rcon('tp CRMPPlaylist 0 100 0')
    set_biome('minecraft:plains')
    (OUT / 'check-plains').write_text('ready')
    wait_for(marker('cold-plains'), 'actual source default selects and decodes pewter MP3 in daytime plains')
    set_biome('minecraft:beach')
    (OUT / 'check-beach').write_text('ready')
    wait_for(marker('cold-resumed'), 'beach track, real external-music yield, and MP3 resume')
    rcon('crmp apply playlist_live.json')
    wait_for(marker('cold-server-live'), 'auto mode still accepts a deliberate live server revision')
    finish_client(cold, 'cold')

    # No files from the first client are reset here: this is a fresh Minecraft
    # process reading the setting persisted by the real preset-screen buttons.
    restart = start('restart', 'runCiPlaylist', 'restart', 'ci-playlist')
    finish_client(restart, 'restart')
    for mode in ('migration', 'edited', 'missing', 'corrupt'):
        child = start(mode, 'runCiPlaylist', mode, 'ci-playlist-' + mode)
        finish_client(child, mode)
    for filename, before in unchanged.items():
        after = hashlib.sha256(Path(filename).read_bytes()).hexdigest()
        if before != after:
            raise RuntimeError('Migration overwrote an existing player JSON file: ' + Path(filename).parent.parent.parent.name)
    (OUT / 'existing-config-preservation.json').write_text(json.dumps({
        'untouched_beta1_json_preserved': True, 'edited_json_preserved': True,
        'scope': 'Synthetic files in disposable hosted client directories only',
    }, indent=2))
    rcon('stop')
    server.wait(timeout=90)
    if server.returncode:
        raise RuntimeError('Playlist dedicated server failed: ' + str(server.returncode))
    success = True
finally:
    (OUT / 'playlist-smoke-summary.json').write_text(json.dumps({
        'success': success, 'hosted': True, 'source_commit': product_commit,
        'harness_commit': os.environ.get('GITHUB_SHA'),
        'run_id': os.environ.get('GITHUB_RUN_ID'), 'run_attempt': os.environ.get('GITHUB_RUN_ATTEMPT'),
        'client_cases': case_results, 'audio_device': 'OpenAL null driver',
        'private_recordings_used': False,
        'runtime_source': 'Exact production client JAR plus a separate CI probe; dedicated server uses development classes from this commit',
        'packaged_jar_file': deliverable.name if deliverable else None,
        'packaged_jar_sha256': deliverable_sha256,
        'limitations': [
            'Actual private MP3 recordings were not decoded, played, or redistributed in hosted tests.',
            'No human listening test and no full Cobblemon Unyielding modpack runtime.',
            'External-music yield uses an original CRMP sound, not Cobblemon battle integration.',
            'Source mapping structure is exact; hosted MP3 bodies are newly synthesized rights-cleared tones.',
            'Screenshots are original context/UI frames; audio and migration correctness require the paired logs/results.',
        ],
    }, indent=2) + '\n')
    for process, logfile in reversed(processes):
        if process.poll() is None:
            os.killpg(process.pid, signal.SIGTERM)
            try:
                process.wait(timeout=15)
            except subprocess.TimeoutExpired:
                os.killpg(process.pid, signal.SIGKILL)
        logfile.close()
