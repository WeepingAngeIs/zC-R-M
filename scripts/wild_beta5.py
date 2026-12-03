"""One native R challenge and Fight/Thunderbolt victory on unchanged beta.5."""
import os
import shutil
import signal
import subprocess
import time
import battle_smoke as fixture
from wild_beta5_common import *

require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('CRMP_WILD_BETA5') == 'true', 'Hosted wild-beta.5 fixture only')
OUT = ROOT / 'build/ci/wild-beta5'
SERVER, CLIENT = ROOT / 'run/ci-wild-beta5-server', ROOT / 'run/ci-wild-beta5-client'
OUT.mkdir(parents=True, exist_ok=True)
entry = candidate()
JAR = ROOT / entry['file']
fixture.OUT, fixture.SERVER, fixture.CLIENT = OUT, SERVER, CLIENT
fixture.JAR, fixture.JAR_SHA, fixture.JAR_BYTES, fixture.PRODUCT = JAR, JAR_SHA, JAR_BYTES, SOURCE
processes = []
started = time.monotonic()


def properties():
    return ['-PcrmpBattleOnly=true', '-PcrmpBattleCases=true', '-PcrmpWildBeta5=true', '-PcrmpBattleJar=' + JAR_NAME,
            '-PcrmpBattleServerDir=' + SERVER.name, '-PcrmpBattleClientDir=' + CLIENT.name]


def start(role, task):
    directory = OUT / role
    directory.mkdir(parents=True, exist_ok=True)
    log = (directory / 'process.log').open('w')
    command = ['gradle', '--no-daemon', '-Dorg.gradle.jvmargs=-Xmx768m'] + properties() + [task, '--stacktrace']
    if role == 'client':
        command = ['xvfb-run', '-a', '-s', '-screen 0 1280x900x24'] + command
    env = dict(os.environ, CRMP_BATTLE_JAR_SHA256=JAR_SHA, CRMP_BATTLE_JAR_SOURCE_COMMIT=SOURCE,
               CRMP_BATTLE_JAR_BYTES=str(JAR_BYTES), CRMP_WILD_OUTPUT=str(directory),
               CRMP_CASE='wild-victory', CRMP_CASE_OUTPUT=str(directory))
    child = subprocess.Popen(command, stdout=log, stderr=subprocess.STDOUT, start_new_session=True, env=env)
    processes.append((role, child, log))
    return child


def wait_for(predicate, description, timeout=600):
    until = time.monotonic() + timeout
    while time.monotonic() < until:
        for role in ('server', 'client'):
            for name in ('failure.json', 'server-failure.json'):
                path = OUT / role / name
                if path.exists():
                    raise RuntimeError(role + ': ' + str(read(path)))
        if predicate():
            print('PASS WILD BETA.5:', description, flush=True)
            return
        for role, child, _ in processes:
            if child.poll() is not None and (role == 'server' or child.returncode != 0 or not (OUT / role / 'battle-finished.json').exists()):
                raise RuntimeError(role + ' exited before ' + description)
        time.sleep(1)
    raise TimeoutError(description)


success, error = False, None
try:
    require(not SERVER.exists() and not CLIENT.exists(), 'Refusing to overwrite a fixture directory')
    deps = [fixture.official_dependency(pin) for pin in fixture.PINS]
    playlist, override = fixture.audio_fixtures(deps[0])
    fixture.setup_files(deps, playlist, override)
    with (OUT / 'probe-compile.log').open('w') as log:
        subprocess.run(['gradle', '--no-daemon', '-Dorg.gradle.jvmargs=-Xmx2G'] + properties()
                       + ['compilePackagedProbeJava', 'processPackagedProbeResources', 'verifyBattleProbeIsolation', '--stacktrace'],
                       stdout=log, stderr=subprocess.STDOUT, check=True, timeout=900)
    server = start('server', 'runCiBattleServer')
    wait_for(lambda: (OUT / 'server/server-ready.json').exists(), 'exact packaged dedicated server ready')
    wait_for(lambda: (SERVER / 'logs/latest.log').exists() and 'Done (' in (SERVER / 'logs/latest.log').read_text(errors='replace'), 'server listening')
    for command in ('gamerule doDaylightCycle false', 'gamerule doMobSpawning false', 'gamerule spawnRadius 0',
                    'time set noon', 'weather clear', 'forceload add -16 -16 16 16'):
        fixture.rcon(command)
    fixture.set_biome('minecraft:plains')
    for command in ('fill -16 99 -16 16 99 16 minecraft:stone', 'fill -16 100 -16 16 106 16 minecraft:air', 'setworldspawn 0 100 0'):
        fixture.rcon(command)
    client = start('client', 'runCiBattleClient')
    wait_for(lambda: (OUT / 'client/battle-connected.json').exists(), 'real client connected')
    for command in ('gamemode survival CRMPBattle', 'tp CRMPBattle 0 100 0 0 0',
                    'givepokemonother CRMPBattle pikachu level=100 moves=thunderbolt',
                    'spawnpokemonat 0 100 5 magikarp level=1',
                    'tag @e[type=cobblemon:pokemon,x=0,y=100,z=5,distance=..3,limit=1] add crmp_battle_fixture',
                    'data merge entity @e[tag=crmp_battle_fixture,limit=1] {NoAI:1b,Silent:1b,PersistenceRequired:1b}'):
        fixture.rcon(command)
    (OUT / 'client/setup-ready').write_text('Existing approved wild fixture; native R entry, Fight/Thunderbolt victory only.\n')
    wait_for(lambda: (OUT / 'client/battle-active.json').exists() and (OUT / 'server/server-battle-started.json').exists(),
             'native wild battle observed on both real endpoints')
    fixture.set_biome('minecraft:beach')
    fixture.rcon('time set midnight')
    (OUT / 'client/priority-ready').write_text('Current nighttime beach replaces old daytime plains during the same native wild battle.\n')
    wait_for(lambda: (OUT / 'client/battle-finished.json').exists(), 'one native wild victory and exactly one current ambient return')
    client.wait(timeout=90)
    finished = read(OUT / 'client/battle-finished.json')
    begun, ended = read(OUT / 'server/server-battle-started.json'), read(OUT / 'server/server-battle-ended.json')
    require(client.returncode == 0 and finished['success'] is True and finished['packagedRuntime']['jarSha256'] == JAR_SHA,
            'Exact packaged client did not finish')
    require(ended['endResult'] == 'VICTORY' and ended['ended'] and ended['isPvW'] and not ended['isPvN'] and not ended['isPvP']
            and not ended['fled'] and not ended['forfeited']
            and begun['battleId'] == ended['battleId'] == finished['battleId'], 'Not the same genuine native wild victory')
    fixture.rcon('stop'); server.wait(timeout=90)
    timing = read(OUT / 'server/server-timing.json')
    require(server.returncode == 0 and timing['battleObserved'] and timing['battleEnded'], 'Authoritative server did not finish')
    candidate()
    success = True
except Exception as failure:
    error = str(failure)
    print('WILD BETA.5 FAILED:', error, flush=True)
finally:
    for role, child, log in reversed(processes):
        if child.poll() is None:
            if role == 'server':
                try:
                    fixture.rcon('stop'); child.wait(timeout=20)
                except Exception:
                    pass
            if child.poll() is None:
                os.killpg(child.pid, signal.SIGTERM)
                try:
                    child.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    os.killpg(child.pid, signal.SIGKILL)
        log.close()
    for role, directory in (('server', SERVER), ('client', CLIENT)):
        path = directory / 'logs/latest.log'
        if path.exists():
            (OUT / role).mkdir(parents=True, exist_ok=True)
            shutil.copyfile(path, OUT / role / 'latest.log')
    write(OUT / 'runtime-result.json', {
        'success': success, 'error': error, 'source_commit': SOURCE, 'harness_commit': os.environ['GITHUB_SHA'],
        'run_id': os.environ['GITHUB_RUN_ID'], 'run_attempt': os.environ['GITHUB_RUN_ATTEMPT'],
        'jar_sha256': JAR_SHA, 'jar_bytes': JAR_BYTES, 'private_recordings_used': False,
        'dependencies': fixture.dependencies, 'elapsed_seconds': time.monotonic() - started,
        'scope': 'One native R wild challenge and Fight/Thunderbolt victory on unchanged beta.5, with context changed to nighttime beach during battle and exactly one current ambient return.',
        'limitations': ['Original approved CC0 synthetic tones only; no private soundtrack, full pack, human listening or physical audio output.',
                        'One deterministic native wild encounter; no beta.5 trainer/PvP/flee sweep or long-session stress claim.',
                        'Exactly-once return observed before the eight-second ambient fixture naturally ends; battle channel loops its approved three-second CC0 stream normally.',
                        'Existing config/default/rejoin and historical portal/trainer/wild/PvP evidence was retained without rerunning it.'],
    })
if not success:
    raise SystemExit(error or 'Native wild battle verification incomplete')
