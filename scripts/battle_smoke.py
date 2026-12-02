"""Real Cobblemon battle on an audited packaged binary; hosted CC0 fixtures only."""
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
import urllib.request
import zipfile

if os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('CRMP_BATTLE_ONLY') != 'true':
    raise SystemExit('This continuation runs only in the authorized free GitHub-hosted battle workflow.')

ROOT = Path.cwd()
OUT = ROOT / 'build/ci/battle'
GENERATED = ROOT / 'build/generated/battle-fixture'
SERVER = ROOT / 'run/ci-battle-server'
CLIENT = ROOT / 'run/ci-battle-client'
FIX = os.environ.get('CRMP_BATTLE_FIX') == 'true'
RESUME = os.environ.get('CRMP_BATTLE_FIX_RESUME') == 'true'
PRODUCT = '60128be9aeade136d8dbe5ab55cb435e77d27312' if RESUME else os.environ['GITHUB_SHA'] if FIX else 'fb86ebd759ea110932e7a0641b84aa5d00a14d11'
JAR_SHA = 'ff450e9f8a81cb6d1fb080cf37f179e2d3b4b193ce4ff6efe0888cde248b2c04'
JAR_BYTES = 950141
JAR = ROOT / 'build/libs' / ('cobblemon-reactive-music-presets-0.1.0-beta.3.jar' if FIX else 'cobblemon-reactive-music-presets-0.1.0-beta.2.jar')
PACK = 'Cobblemon-Unyielding-ReactiveMusic-UwU-v4.zip'
PASSWORD = 'disposable-battle-fixture-only'
PINS = [
    {'id': 'cobblemon', 'version': '1.8.4+1.21.1', 'modrinth_version': 'xsVHrAsY',
     'name': 'Cobblemon-neoforge-1.8.4+1.21.1.jar', 'size': 141635727,
     'url': 'https://cdn.modrinth.com/data/MdwFAVRL/versions/xsVHrAsY/Cobblemon-neoforge-1.8.4%2B1.21.1.jar',
     'sha512': '060579fb8ac67ddd131c9cc9076ef512cda9e66e7a584c7c82326be9ef0cbb69ce6c99ff772aa78f990dc1b771bac02f3bbba68a9c7ff68c557009c64f733d04',
     'license': 'MPL-2.0', 'source_tag': '1.8.4', 'source_commit': 'b79dbcca802e10fb7eda89c568a874f7891a2d28'},
    {'id': 'kotlinforforge', 'version': '5.13.0', 'modrinth_version': '9ZlVvei8',
     'name': 'kotlinforforge-5.13.0-all.jar', 'size': 7364729,
     'url': 'https://cdn.modrinth.com/data/ordsPcFz/versions/9ZlVvei8/kotlinforforge-5.13.0-all.jar',
     'sha512': '64a26f73e3299ad09b350d3421e3f97a5ccd158d1936fb50fc57f3c88bf6fd33814568bf43a0886f79ada4be65d65d232d9e20a901833150ec5b89a01c46d459',
     'license': 'LGPL-2.1-only', 'pin_basis': 'Previously verified Unyielding KFF 5.13.0 baseline'},
]
processes = []
dependencies = []
success = False
error = None
started = time.monotonic()
OUT.mkdir(parents=True, exist_ok=True)
GENERATED.mkdir(parents=True, exist_ok=True)


def write_json(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, indent=2) + '\n')


def digest(path, kind='sha256'):
    value = hashlib.new(kind)
    with path.open('rb') as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b''):
            value.update(chunk)
    return value.hexdigest()


def official_dependency(pin):
    target = GENERATED / 'dependencies' / pin['name']
    target.parent.mkdir(parents=True, exist_ok=True)
    metadata_url = 'https://api.modrinth.com/v2/version/' + pin['modrinth_version']
    request = urllib.request.Request(metadata_url, headers={'User-Agent': 'CRMP-authorized-hosted-verification/1.0'})
    with urllib.request.urlopen(request, timeout=30) as response:
        metadata = json.load(response)
    matches = [entry for entry in metadata['files'] if entry['filename'] == pin['name']]
    if len(matches) != 1 or matches[0]['hashes']['sha512'] != pin['sha512'] or matches[0]['size'] != pin['size']:
        raise RuntimeError('Official pinned dependency metadata changed: ' + pin['id'])
    if '1.21.1' not in metadata['game_versions'] or 'neoforge' not in metadata['loaders']:
        raise RuntimeError('Pinned dependency is not the authorized Minecraft/NeoForge variant')
    if not target.exists() or target.stat().st_size != pin['size'] or digest(target, 'sha512') != pin['sha512']:
        temporary = target.with_suffix('.part')
        for attempt in range(3):
            try:
                request = urllib.request.Request(pin['url'], headers={'User-Agent': 'CRMP-authorized-hosted-verification/1.0'})
                size = 0
                with urllib.request.urlopen(request, timeout=45) as response, temporary.open('wb') as stream:
                    if response.geturl().split('/')[2] != 'cdn.modrinth.com':
                        raise RuntimeError('Unexpected dependency download host')
                    while True:
                        chunk = response.read(1024 * 1024)
                        if not chunk:
                            break
                        size += len(chunk)
                        if size > pin['size']:
                            raise RuntimeError('Pinned dependency exceeds its exact size')
                        stream.write(chunk)
                if size != pin['size'] or digest(temporary, 'sha512') != pin['sha512']:
                    raise RuntimeError('Pinned dependency digest mismatch: ' + pin['id'])
                temporary.replace(target)
                break
            except Exception:
                temporary.unlink(missing_ok=True)
                if attempt == 2:
                    raise
    observed = dict(pin, sha256=digest(target), metadata_url=metadata_url,
                    downloaded_to_disposable_runner_only=True, binary_in_evidence=False)
    dependencies.append(observed)
    write_json(OUT / 'dependencies.json', dependencies)
    print('VERIFIED DEPENDENCY:', pin['name'], observed['sha256'], flush=True)
    return target


def audio_fixtures(cobblemon):
    source_path = ROOT / 'src/test/resources/legacy/unyielding-v4/ReactiveMusic.yaml'
    source = source_path.read_text()
    aliases = sorted(set(re.findall(r'^\s+- "([a-z0-9_]+)"\s*$', source, re.MULTILINE)))
    entries = len(re.findall(r'^  - events:', source, re.MULTILINE))
    if len(aliases) != 32 or entries != 92:
        raise RuntimeError('Source mapping fixture changed')
    source_hash = digest(source_path)
    if source_hash != '60fc974b5402c7d861fe826709fb55d300037d554a0cbd17d7bf46c473a6d019':
        raise RuntimeError('Source mapping bytes differ from the previously inspected Unyielding metadata')
    sounds = {}
    for index, alias in enumerate(aliases):
        path = GENERATED / (alias + '.mp3')
        subprocess.run([
            'ffmpeg', '-nostdin', '-hide_banner', '-loglevel', 'error', '-y',
            '-f', 'lavfi', '-i', f'sine=frequency={165 + index * 11}:duration=8:sample_rate=44100',
            '-af', 'volume=0.12,afade=t=in:d=0.1,afade=t=out:st=7.8:d=0.2',
            '-ac', '2', '-codec:a', 'libmp3lame', '-b:a', '64k', '-map_metadata', '-1', str(path),
        ], check=True, timeout=30)
        sounds[alias] = path.read_bytes()
    pack_path = GENERATED / PACK
    with zipfile.ZipFile(pack_path, 'w', compression=zipfile.ZIP_STORED) as pack:
        pack.writestr('ReactiveMusic.yaml', source)
        pack.writestr('MANIFEST.json', json.dumps({
            'name': 'Cobblemon Unyielding', 'version': '2.3.6', 'track_count': 32, 'entry_count': 92,
            'sha256': {alias + '.mp3': hashlib.sha256(raw).hexdigest() for alias, raw in sounds.items()},
        }, indent=2))
        pack.writestr('TRACK_ALIASES.txt', '\n'.join(alias + '.mp3 -> Original CC0 hosted test tone' for alias in aliases))
        for alias, raw in sounds.items():
            pack.writestr('music/' + alias + '.mp3', raw)
    oggs = {}
    for name, frequency in [('battle_loop', 880), ('vanilla_probe', 1100)]:
        path = GENERATED / (name + '.ogg')
        subprocess.run([
            'ffmpeg', '-nostdin', '-hide_banner', '-loglevel', 'error', '-y',
            '-f', 'lavfi', '-i', f'sine=frequency={frequency}:duration=3:sample_rate=44100',
            '-af', 'volume=0.12,afade=t=in:d=0.05,afade=t=out:st=2.95:d=0.05',
            '-ac', '2', '-c:a', 'libvorbis', '-q:a', '2', '-map_metadata', '-1', str(path),
        ], check=True, timeout=30)
        oggs[name] = path.read_bytes()
    with zipfile.ZipFile(cobblemon) as archive:
        official_sounds = json.loads(archive.read('assets/cobblemon/sounds.json'))
    battle_events = [name for name in official_sounds if name.startswith('battle.')]
    if not all(name in battle_events for name in ('battle.pvw.default', 'battle.pvp.default', 'battle.pvn.default')):
        raise RuntimeError('Pinned Cobblemon battle event definitions changed')
    override_path = GENERATED / 'crmp-battle-fixtures.zip'
    definition = lambda name: {'replace': True, 'sounds': [{'name': 'crmp_ci:' + name, 'stream': True}]}
    with zipfile.ZipFile(override_path, 'w', compression=zipfile.ZIP_STORED) as pack:
        pack.writestr('pack.mcmeta', json.dumps({'pack': {'pack_format': 34,
                       'description': 'CRMP hosted CI: original CC0 short tones; no private or commercial recordings'}}))
        pack.writestr('LICENSE.txt', 'Original mathematically synthesized fixture tones dedicated to CC0-1.0. No samples or melodies.\n')
        pack.writestr('assets/cobblemon/sounds.json', json.dumps({name: definition('battle_loop') for name in battle_events}))
        pack.writestr('assets/minecraft/sounds.json', json.dumps({name: definition('vanilla_probe') for name in (
            'music.menu', 'music.game', 'music.creative', 'music.under_water', 'music.overworld.day',
        )}))
        for name, raw in oggs.items():
            pack.writestr('assets/crmp_ci/sounds/' + name + '.ogg', raw)
    write_json(OUT / 'fixture-provenance.json', {
        'recordings_license': 'CC0-1.0', 'audio_source': 'Newly synthesized short sine waves using hosted FFmpeg, no samples or melodies',
        'private_recordings_used': False, 'private_pack_copied': False, 'audio_in_evidence': False,
        'source_rule_file': str(source_path.relative_to(ROOT)), 'source_rule_sha256': source_hash,
        'rules': entries, 'aliases': aliases, 'mp3_seconds_per_fixture': 8, 'ogg_seconds_per_fixture': 3,
        'legacy_fixture_sha256': digest(pack_path), 'battle_override_sha256': digest(override_path),
        'battle_event_overrides': battle_events, 'resolved_audio_namespace': 'crmp_ci',
        'distinction': 'Exact previously inspected mapping metadata; recordings are entirely synthetic and do not represent Anya\'s private tracks.',
    })
    return pack_path, override_path


def setup_files(deps, playlist, override):
    for directory in (SERVER, CLIENT):
        (directory / 'mods').mkdir(parents=True, exist_ok=True)
        for jar in [JAR] + deps:
            shutil.copyfile(jar, directory / 'mods' / jar.name)
        write_json(directory / 'config/cobblemon/main.json', {
            'enableSpawning': False, 'autoUpdateShowdown': False, 'exportStarterConfig': True,
        })
        write_json(directory / 'config/cobblemon/starters.json', {
            'allowStarterOnJoin': False, 'promptStarterOnceOnly': True, 'useConfigStarters': False,
        })
    (SERVER / 'eula.txt').write_text('eula=true\n')
    (SERVER / 'server.properties').write_text('\n'.join([
        'online-mode=false', 'server-ip=127.0.0.1', 'server-port=25565',
        'enable-rcon=true', 'rcon.port=25575', 'rcon.password=' + PASSWORD,
        'view-distance=3', 'simulation-distance=2', 'spawn-protection=0',
        'level-type=minecraft:flat', 'generate-structures=false', 'max-players=2',
        'difficulty=peaceful', 'sync-chunk-writes=false', 'max-tick-time=120000',
    ]) + '\n')
    (CLIENT / 'options.txt').write_text('\n'.join([
        'onboardAccessibility:false', 'skipMultiplayerWarning:true', 'pauseOnLostFocus:false',
        'renderDistance:3', 'simulationDistance:2', 'maxFps:60', 'graphicsMode:0',
        'soundCategory_master:1.0', 'soundCategory_music:1.0', 'tutorialStep:none', 'guiScale:2',
        'resourcePacks:["vanilla","mod_resources","file/crmp-battle-fixtures.zip"]',
        'incompatibleResourcePacks:[]',
    ]) + '\n')
    (CLIENT / 'resourcepacks').mkdir(exist_ok=True)
    shutil.copyfile(playlist, CLIENT / 'resourcepacks' / PACK)
    shutil.copyfile(override, CLIENT / 'resourcepacks' / override.name)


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
                raise RuntimeError('Disposable RCON authentication failed')
            return answer[8:-2].decode(errors='replace')
        exchange(3, PASSWORD)
        result = exchange(2, command)
        print('BATTLE RCON:', command, '=>', result, flush=True)
        with (OUT / 'fixture-commands.jsonl').open('a') as log:
            log.write(json.dumps({'command': command, 'result': result}) + '\n')
        if any(word in result.lower() for word in ('unknown or incomplete command', 'incorrect argument', 'unknown command')):
            raise RuntimeError('Fixture command rejected: ' + result)
        return result


def start(name, task, client=False):
    logfile = (OUT / (name + '-process.log')).open('w')
    command = ['gradle', '--no-daemon', '-Dorg.gradle.jvmargs=-Xmx768m',
               '-PcrmpBattleOnly=true', '-PcrmpBattleJar=' + JAR.name, task, '--stacktrace']
    if client:
        command = ['xvfb-run', '-a', '-s', '-screen 0 1024x768x24'] + command
    environment = dict(os.environ, CRMP_BATTLE_JAR_SHA256=JAR_SHA, CRMP_BATTLE_JAR_SOURCE_COMMIT=PRODUCT,
                       CRMP_BATTLE_JAR_BYTES=str(JAR_BYTES))
    child = subprocess.Popen(command, stdout=logfile, stderr=subprocess.STDOUT, start_new_session=True, env=environment)
    processes.append((name, child, logfile))
    return child


def wait_for(predicate, description, timeout=480):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        for name in ('failure.json', 'server-failure.json'):
            failed = OUT / name
            if failed.exists():
                raise RuntimeError(failed.read_text())
        if predicate():
            print('PASS BATTLE:', description, flush=True)
            return
        for name, child, _ in processes:
            code = child.poll()
            if code is not None and (code != 0 or name == 'server'):
                raise RuntimeError(f'{name} exited before {description}: {code}; see {name}-process.log')
        time.sleep(1)
    raise TimeoutError(description)


def marker(name):
    return lambda: (OUT / (name + '.json')).exists()


def set_biome(biome):
    for _ in range(30):
        response = rcon('fillbiome -16 96 -16 16 112 16 ' + biome)
        if 'not loaded' not in response.lower():
            if not re.match(r'^[1-9]\d* biome (?:entry/entries|entries|entry) set between ', response):
                raise RuntimeError('Biome fixture command failed: ' + response)
            return
        time.sleep(1)
    raise TimeoutError('Disposable biome chunks did not load')



def main():
    global JAR_SHA, JAR_BYTES, success, error
    try:
        if FIX:
            audit = json.loads((ROOT / 'build/ci/archive-audit.json').read_text())
            if not isinstance(audit, list) or len(audit) != 1 or audit[0].get('source_commit') != PRODUCT or audit[0].get('file') != str(JAR.relative_to(ROOT)):
                raise RuntimeError('New candidate has no matching build/rights audit')
            JAR_SHA = audit[0]['sha256']
            JAR_BYTES = audit[0]['bytes']
            if not re.fullmatch('[0-9a-f]{64}', JAR_SHA) or JAR_BYTES <= 0:
                raise RuntimeError('Invalid candidate artifact identity')
        if not JAR.exists() or JAR.stat().st_size != JAR_BYTES or digest(JAR) != JAR_SHA:
            raise RuntimeError('Exact audited candidate JAR is missing or modified')
        deps = [official_dependency(pin) for pin in PINS]
        playlist, override = audio_fixtures(deps[0])
        setup_files(deps, playlist, override)
        with (OUT / 'probe-compile.log').open('w') as log:
            subprocess.run(['gradle', '--no-daemon', '-Dorg.gradle.jvmargs=-Xmx2G', '-PcrmpBattleOnly=true', '-PcrmpBattleJar=' + JAR.name,
                            'compilePackagedProbeJava', 'processPackagedProbeResources', 'verifyBattleProbeIsolation', '--stacktrace'],
                           stdout=log, stderr=subprocess.STDOUT, check=True, timeout=900)
        server = start('server', 'runCiBattleServer')
        wait_for(marker('server-ready'), 'dedicated server loaded the exact packaged JAR and pinned Cobblemon')
        wait_for(lambda: 'Done (' in (SERVER / 'logs/latest.log').read_text(errors='replace'), 'dedicated server is ready')
        rcon('gamerule doDaylightCycle false')
        rcon('gamerule doMobSpawning false')
        rcon('time set noon')
        rcon('weather clear')
        rcon('forceload add -16 -16 16 16')
        set_biome('minecraft:plains')
        rcon('fill -16 99 -16 16 99 16 minecraft:stone')
        rcon('fill -16 100 -16 16 106 16 minecraft:air')
        rcon('setworldspawn 0 100 0')
        client = start('client', 'runCiBattleClient', True)
        wait_for(marker('battle-connected'), 'actual title screen and dedicated-server connection')
        rcon('gamemode survival CRMPBattle')
        rcon('tp CRMPBattle 0 100 0 0 0')
        rcon('givepokemonother CRMPBattle pikachu level=100 moves=thunderbolt')
        rcon('spawnpokemonat 0 100 5 magikarp level=1')
        tagged = rcon('tag @e[type=cobblemon:pokemon,x=0,y=100,z=5,distance=..3,limit=1] add crmp_battle_fixture')
        if 'No entity was found' in tagged:
            raise RuntimeError('Actual wild fixture did not spawn')
        rcon('data merge entity @e[tag=crmp_battle_fixture,limit=1] {NoAI:1b,Silent:1b,PersistenceRequired:1b}')
        (OUT / 'setup-ready').write_text('Party and wild fixture ready for ordinary player R input.\n')
        wait_for(marker('battle-active'), 'real wild battle UI and exclusive original battle fixture audio')
        wait_for(marker('server-battle-started'), 'authoritative server registered this player battle')
        set_biome('minecraft:beach')
        rcon('time set midnight')
        (OUT / 'priority-ready').write_text('Real beach + night context; battle must retain audio priority.\n')
        wait_for(marker('battle-finished'), 'actual Fight/Thunderbolt victory, new ambient context, independent title return', timeout=600)
        client.wait(timeout=90)
        if client.returncode:
            raise RuntimeError('Packaged client exit failed: ' + str(client.returncode))
        result = json.loads((OUT / 'battle-finished.json').read_text())
        if not result.get('success') or result.get('packagedRuntime', {}).get('jarSha256') != JAR_SHA:
            raise RuntimeError('Final client evidence is not a successful exact-JAR result')
        ended = json.loads((OUT / 'server-battle-ended.json').read_text())
        if ended.get('endResult') != 'VICTORY' or not ended.get('ended'):
            raise RuntimeError('Real server battle did not end by victory: ' + str(ended))
        client_battle = json.loads((OUT / 'battle-active.json').read_text())
        client_id = client_battle.get('battleId')
        server_started = json.loads((OUT / 'server-battle-started.json').read_text())
        if not client_id or client_id != ended.get('battleId') or client_id != server_started.get('battleId'):
            raise RuntimeError('Client/server battle identity differs')
        write_json(OUT / 'battle-identity.json', {
            'success': True, 'server_battle_id': ended.get('battleId'), 'client_battle_id': client_id,
            'end_result': ended.get('endResult'), 'path': 'Ordinary R press/release then visible Fight/Thunderbolt mouse clicks',
            'admin_stop_used': False, 'direct_battle_state_mutation': False,
            'scope': 'Real Cobblemon engine with disposable party/wild fixture; no screenshot for server-only state assertion',
        })
        rcon('stop')
        server.wait(timeout=90)
        if server.returncode:
            raise RuntimeError('Dedicated server exit failed: ' + str(server.returncode))
        success = True
    except Exception as failure:
        error = str(failure)
        print('BATTLE VERIFICATION FAILED:', error, flush=True)
        raise
    finally:
        for name, process, logfile in reversed(processes):
            if process.poll() is None:
                if name == 'server':
                    try:
                        rcon('stop')
                        process.wait(timeout=20)
                    except Exception:
                        pass
                if process.poll() is None:
                    os.killpg(process.pid, signal.SIGTERM)
                    try:
                        process.wait(timeout=15)
                    except subprocess.TimeoutExpired:
                        os.killpg(process.pid, signal.SIGKILL)
            logfile.close()
        for name, directory in [('server', SERVER), ('client', CLIENT)]:
            path = directory / 'logs/latest.log'
            if path.exists():
                shutil.copyfile(path, OUT / (name + '-latest.log'))
        write_json(OUT / 'runtime-result.json', {
            'success': success, 'error': error, 'source_commit': PRODUCT,
            'harness_commit': os.environ.get('GITHUB_SHA'), 'run_id': os.environ.get('GITHUB_RUN_ID'),
            'run_attempt': os.environ.get('GITHUB_RUN_ATTEMPT'), 'packaged_jar_file': JAR.name,
            'packaged_jar_sha256': JAR_SHA, 'private_recordings_used': False, 'dependencies': dependencies,
            'packaged_jar_bytes': JAR_BYTES,
            'minecraft': '1.21.1', 'neoforge': '21.1.249', 'java': '21', 'hosted': True,
            'elapsed_seconds': time.monotonic() - started,
            'runtime_source': 'Exact audited production CRMP JAR on both sides; separate source-only CI observer/driver',
            'audio_device': 'OpenAL null output; real decoded sources and channel state, no human listening',
            'previous_evidence_reused': {'run_id': '46833256843' if RESUME else '46809511208' if FIX else '46736208923',
                'historical_beta2_unit_tests': 78, 'candidate_focused_tests': 5 if RESUME else None,
                'original_screenshots': 35 if RESUME else 34 if FIX else 26},
            'regression_contract': 'First post-battle ambient source must be the current nighttime-beach track; zero stale source events or playing-channel samples.',
            'limitations': [
                'No private recordings copied, decoded, heard or included. Exact source mapping metadata uses short original CC0 fixtures.',
                'No full Unyielding pack, FancyMenu/custom battle-songpack, Windows/audio-device or human-listening verification.',
                'Screenshots show actual game/UI context. Paired audio-channel observations and assertions, not pictures, establish audio behavior.',
                'Any vanilla menu source before the first CRMP source is recorded separately. Zero overlap applies throughout; zero vanilla playback applies once CRMP playback starts.',
                'Normal wild battle Fight/Thunderbolt/victory is the exercised battle path; PvP/trainer/flee variants are outside this run.',
                'Only this open battle gap is executed; prior migration/reload/cache/headless regression evidence is reused with its original run.',
            ],
        })


if __name__ == "__main__":
    main()
