"""Only the new native portal round trip on the retained exact candidate."""
import json
import os
import re
import shutil
import signal
import subprocess
import time
import zipfile
import battle_smoke as fixture
from handoff_common import *

require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('CRMP_HANDOFF_ONLY') == 'true',
        'Dimension launch belongs only to the authorized standard hosted workflow')
OUT = ROOT / 'build/ci/handoff'
SERVER = ROOT / 'run/ci-handoff-server'
CLIENT = ROOT / 'run/ci-handoff-client'
JAR = ROOT / 'build/libs' / JAR_NAME
OUT.mkdir(parents=True, exist_ok=True)
fixture.OUT, fixture.SERVER, fixture.CLIENT = OUT, SERVER, CLIENT
fixture.JAR, fixture.JAR_SHA, fixture.JAR_BYTES, fixture.PRODUCT = JAR, JAR_SHA, JAR_BYTES, SOURCE
processes = []
started = time.monotonic()


def properties():
    return ['-PcrmpBattleOnly=true', '-PcrmpHandoffOnly=true', '-PcrmpBattleJar=' + JAR_NAME,
            '-PcrmpBattleServerDir=' + SERVER.name, '-PcrmpBattleClientDir=' + CLIENT.name]


def start(role, task):
    directory = OUT / role
    directory.mkdir(parents=True, exist_ok=True)
    log = (directory / 'process.log').open('w')
    command = ['gradle', '--no-daemon', '-Dorg.gradle.jvmargs=-Xmx768m'] + properties() + [task, '--stacktrace']
    if role == 'client':
        command = ['xvfb-run', '-a', '-s', '-screen 0 1024x768x24'] + command
    env = dict(os.environ, CRMP_BATTLE_JAR_SHA256=JAR_SHA, CRMP_BATTLE_JAR_SOURCE_COMMIT=SOURCE,
               CRMP_BATTLE_JAR_BYTES=str(JAR_BYTES), CRMP_HANDOFF_OUTPUT=str(directory))
    process = subprocess.Popen(command, stdout=log, stderr=subprocess.STDOUT, start_new_session=True, env=env)
    processes.append((role, process, log))
    return process


def wait_for(predicate, description, timeout=600):
    until = time.monotonic() + timeout
    while time.monotonic() < until:
        for role in ('server', 'client'):
            for name in ('failure.json', 'server-failure.json'):
                path = OUT / role / name
                if path.exists():
                    raise RuntimeError(role + ': ' + str(read(path)))
        if predicate():
            print('PASS DIMENSION HANDOFF:', description, flush=True)
            return
        for role, process, _ in processes:
            if process.poll() is not None and (role == 'server' or process.returncode != 0 or not (OUT / role / 'finished.json').exists()):
                raise RuntimeError(role + ' exited before ' + description + '; inspect process.log')
        time.sleep(1)
    raise TimeoutError(description)


def command_in(dimension, command):
    return fixture.rcon('execute in ' + dimension + ' run ' + command)


def biome(dimension, value):
    for _ in range(45):
        result = command_in(dimension, 'fillbiome -8 96 -8 8 108 8 ' + value)
        if 'not loaded' not in result.lower():
            require(re.match(r'^[1-9]\d* biome (?:entry/entries|entries|entry) set between ', result), 'Biome preparation failed: ' + result)
            return
        time.sleep(1)
    raise TimeoutError('Bounded dimension fixture chunks did not load')


def arena(dimension, block, biome_id):
    command_in(dimension, 'forceload add -16 -16 16 16')
    biome(dimension, biome_id)
    command_in(dimension, 'fill -8 99 -8 8 99 8 ' + block)
    command_in(dimension, 'fill -8 100 -8 8 108 8 minecraft:air')
    command_in(dimension, 'fill -1 99 3 2 103 3 minecraft:obsidian')
    command_in(dimension, 'fill 0 100 3 1 102 3 minecraft:air')
    command_in(dimension, 'setblock 0 100 3 minecraft:fire')
    # A terminal execute condition reports its result to RCON. /say broadcasts
    # only to players/the server log and legitimately has an empty RCON reply.
    result = command_in(dimension, 'execute if block 0 100 3 minecraft:nether_portal')
    require(result.startswith('Test passed'), 'Native portal block check failed: ' + result)


def add_nether_audio_overrides(archive):
    # Extend the existing original tone fixture; never fetch music from another source.
    events = ['music.nether.' + name for name in ('basalt_deltas', 'crimson_forest', 'nether_wastes', 'soul_sand_valley', 'warped_forest')]
    temp = archive.with_suffix('.dimension.tmp')
    with zipfile.ZipFile(archive) as source, zipfile.ZipFile(temp, 'w', compression=zipfile.ZIP_STORED) as target:
        sounds = json.loads(source.read('assets/minecraft/sounds.json'))
        sounds.update({event: {'replace': True, 'sounds': [{'name': 'crmp_ci:vanilla_probe', 'stream': True}]} for event in events})
        for name in source.namelist():
            target.writestr(name, json.dumps(sounds) if name == 'assets/minecraft/sounds.json' else source.read(name))
    temp.replace(archive)
    provenance = read(OUT / 'fixture-provenance.json')
    provenance.update(vanilla_handoff_overrides=events, battle_override_sha256=digest(archive))
    write(OUT / 'fixture-provenance.json', provenance)


error = None
success = False
try:
    require(not SERVER.exists() and not CLIENT.exists(), 'Refusing to overwrite a fixture directory')
    require(JAR.stat().st_size == JAR_BYTES and digest(JAR) == JAR_SHA, 'Exact candidate changed')
    deps = [fixture.official_dependency(pin) for pin in fixture.PINS]
    playlist, override = fixture.audio_fixtures(deps[0])
    add_nether_audio_overrides(override)
    fixture.setup_files(deps, playlist, override)
    with (OUT / 'probe-compile.log').open('w') as log:
        subprocess.run(['gradle', '--no-daemon', '-Dorg.gradle.jvmargs=-Xmx2G'] + properties()
                       + ['compilePackagedProbeJava', 'processPackagedProbeResources', 'verifyBattleProbeIsolation', '--stacktrace'],
                       stdout=log, stderr=subprocess.STDOUT, check=True, timeout=900)
    server = start('server', 'runCiBattleServer')
    wait_for(lambda: (OUT / 'server/server-ready.json').exists(), 'exact packaged server ready')
    wait_for(lambda: (SERVER / 'logs/latest.log').exists() and 'Done (' in (SERVER / 'logs/latest.log').read_text(errors='replace'), 'server listening')
    for command in ('gamerule doDaylightCycle false', 'gamerule doMobSpawning false', 'gamerule spawnRadius 0', 'time set noon', 'weather clear'):
        fixture.rcon(command)
    arena('minecraft:overworld', 'minecraft:stone', 'minecraft:plains')
    arena('minecraft:the_nether', 'minecraft:netherrack', 'minecraft:nether_wastes')
    fixture.rcon('setworldspawn 0 100 0')
    client = start('client', 'runCiBattleClient')
    wait_for(lambda: (OUT / 'client/connected.json').exists(), 'actual dedicated client connected')
    fixture.rcon('gamemode survival CRMPBattle')
    fixture.rcon('tp CRMPBattle 0.5 100 0.5 0 0')
    (OUT / 'client/setup-ready').write_text('Disposable start position and native portal ready.\n')
    wait_for(lambda: (OUT / 'client/nether-active.json').exists() and (OUT / 'server/server-dimension-1.json').exists(),
             'ordinary portal travel and current Nether ambient')
    biome('minecraft:overworld', 'minecraft:beach')
    fixture.rcon('time set midnight')
    (OUT / 'client/return-ready').write_text('Overworld context changed while participant remains in the Nether.\n')
    wait_for(lambda: (OUT / 'client/finished.json').exists() and (OUT / 'server/server-dimension-2.json').exists(),
             'native return with fresh nighttime beach music and no overlap')
    client.wait(timeout=90)
    require(client.returncode == 0, 'Client exit failed')
    finished = read(OUT / 'client/finished.json')
    require(finished.get('success') is True and finished['packagedRuntime']['jarSha256'] == JAR_SHA, 'Exact client completion missing')
    fixture.rcon('stop')
    server.wait(timeout=90)
    require(server.returncode == 0 and read(OUT / 'server/server-finished.json').get('success') is True, 'Authoritative dimension completion missing')
    success = True
except Exception as failure:
    error = str(failure)
    print('DIMENSION HANDOFF FAILED:', error, flush=True)
finally:
    for role, process, log in reversed(processes):
        if process.poll() is None:
            if role == 'server':
                try:
                    fixture.rcon('stop'); process.wait(timeout=20)
                except Exception:
                    pass
            if process.poll() is None:
                os.killpg(process.pid, signal.SIGTERM)
                try:
                    process.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    os.killpg(process.pid, signal.SIGKILL)
        log.close()
    for role, directory in (('server', SERVER), ('client', CLIENT)):
        path = directory / 'logs/latest.log'
        if path.exists():
            (OUT / role).mkdir(parents=True, exist_ok=True)
            shutil.copyfile(path, OUT / role / 'latest.log')
    write(OUT / 'runtime-result.json', {
        'success': success, 'error': error, 'source_commit': SOURCE, 'harness_commit': os.environ['GITHUB_SHA'],
        'run_id': os.environ['GITHUB_RUN_ID'], 'run_attempt': os.environ['GITHUB_RUN_ATTEMPT'],
        'jar_sha256': JAR_SHA, 'jar_bytes': JAR_BYTES, 'rebuilt': HANDOFF_FIX, 'private_recordings_used': False,
        'dependencies': fixture.dependencies, 'elapsed_seconds': time.monotonic() - started,
        'scope': 'One native Nether portal round trip with ordinary registered forward movement and default cooldown. Exact packaged client and server; original CC0 audio only.',
        'reused_run': BASELINE_RUN, 'reused_captures': BASELINE_CAPTURES,
        'limitations': ['No disconnect/rejoin case, full Unyielding/FancyMenu pack, or third-party dimensions are exercised.',
                        'Audio observations use OpenAL null output; no human listening or physical speaker test.',
                        'No private soundtrack is copied, decoded, heard or exported.',
                        'Prior trainer/wild/PvP, defaults/reload and focused test evidence retains its original product and run scope; no beta.4 battle revalidation is claimed and no completed exercise rerun.'],
    })
if not success:
    raise SystemExit(error or 'Dimension handoff incomplete')
