"""One normal native disconnect and same-server rejoin, using unchanged beta.5."""
import os
import shutil
import signal
import subprocess
import time
import battle_smoke as fixture
from rejoin_common import *

require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('CRMP_REJOIN_ONLY') == 'true', 'Hosted Disconnect/rejoin fixture only')
OUT = ROOT / 'build/ci/rejoin'
SERVER, CLIENT = ROOT / 'run/ci-rejoin-server', ROOT / 'run/ci-rejoin-client'
OUT.mkdir(parents=True, exist_ok=True)
entry = candidate()
JAR = ROOT / entry['file']
fixture.OUT, fixture.SERVER, fixture.CLIENT = OUT, SERVER, CLIENT
fixture.JAR, fixture.JAR_SHA, fixture.JAR_BYTES, fixture.PRODUCT = JAR, JAR_SHA, JAR_BYTES, SOURCE
processes = []
started = time.monotonic()


def properties():
    return ['-PcrmpBattleOnly=true', '-PcrmpUiOnly=true', '-PcrmpRejoinOnly=true', '-PcrmpBattleJar=' + JAR_NAME,
            '-PcrmpBattleServerDir=' + SERVER.name, '-PcrmpBattleClientDir=' + CLIENT.name]


def start(role, task):
    directory = OUT / role
    directory.mkdir(parents=True, exist_ok=True)
    log = (directory / 'process.log').open('w')
    command = ['gradle', '--no-daemon', '-Dorg.gradle.jvmargs=-Xmx768m'] + properties() + [task, '--stacktrace']
    if role == 'client':
        command = ['xvfb-run', '-a', '-s', '-screen 0 1600x1000x24'] + command
    env = dict(os.environ, CRMP_BATTLE_JAR_SHA256=JAR_SHA, CRMP_BATTLE_JAR_SOURCE_COMMIT=SOURCE,
               CRMP_BATTLE_JAR_BYTES=str(JAR_BYTES), CRMP_REJOIN_OUTPUT=str(directory))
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
                    error = OUT / role / 'error.txt'
                    raise RuntimeError(role + ': ' + (error.read_text() if error.exists() else str(read(path))))
        if predicate():
            print('PASS REJOIN:', description, flush=True)
            return
        for role, child, _ in processes:
            if child.poll() is not None and (role == 'server' or child.returncode != 0 or not (OUT / role / 'finished.json').exists()):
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
    for command in ('gamerule doDaylightCycle false', 'gamerule doMobSpawning false', 'gamerule spawnRadius 0', 'time set noon', 'weather clear',
                    'forceload add -16 -16 16 16'):
        fixture.rcon(command)
    fixture.set_biome('minecraft:plains')
    for command in ('fill -12 99 -4 12 99 16 minecraft:stone', 'fill -12 100 -4 12 108 16 minecraft:air',
                    'fill -5 100 6 -3 103 8 minecraft:cyan_concrete', 'fill 4 100 6 6 103 8 minecraft:magenta_concrete',
                    'fill -7 100 12 8 100 14 minecraft:gold_block', 'setworldspawn 0 100 0'):
        fixture.rcon(command)
    client = start('client', 'runCiBattleClient')
    wait_for(lambda: (OUT / 'client/connected.json').exists(), 'real client connected')
    fixture.rcon('gamemode survival CRMPBattle')
    fixture.rcon('tp CRMPBattle 0.5 100 0.5 0 8')
    (OUT / 'client/setup-ready').write_text('Same approved bounded daytime plains scene; one native Disconnect and same-server rejoin only.\n')
    wait_for(lambda: (OUT / 'client/finished.json').exists(), 'one native Disconnect and same-server rejoin with one actual fresh intended channel')
    client.wait(timeout=90)
    finished = read(OUT / 'client/finished.json')
    require(client.returncode == 0 and finished['packagedRuntime']['jarSha256'] == JAR_SHA
            and finished['selectedPreset'] == 'auto' and finished['resolvedPreset'] == 'unyielding'
            and finished['screen'] == 'in_world' and finished['newConnection'] and finished['newClientWorld'], 'Client completion/rejoin/identity failed')
    authoritative = read(OUT / 'server/rejoined.json')
    require(authoritative['serverStarts'] == 1 and [e['kind'] for e in authoritative['events']] == ['login', 'logout', 'login'],
            'Dedicated server did not observe one normal rejoin without restart')
    fixture.rcon('stop'); server.wait(timeout=90)
    require(server.returncode == 0 and read(OUT / 'server/server-finished.json').get('success') is True, 'Server completion failed')
    candidate()
    success = True
except Exception as failure:
    error = str(failure)
    print('REJOIN FAILED:', error, flush=True)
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
        'scope': 'One native Pause/Disconnect and Direct Connection to the same running server, actual old-voice release and exactly one same-biome resumed source on unchanged packaged beta.5.',
        'limitations': ['One normal disconnect/rejoin at 1280x720, GUI scale 2; no forced kick, network failure, server restart or repeated reconnect stress test.',
                        'Portal pass remains beta.4; trainer/wild/PvP and prior default/reload cases retain their original candidate and run scope.',
                        'Only original CC0 synthetic test audio; no private soundtrack, full Unyielding/FancyMenu stack, human listening or physical audio output.',
                        'No new production build or passing default, native config switch, GUI-size, portal or battle matrix rerun. Exactly-once resume is observed before the eight-second fixture naturally ends.'],
    })
if not success:
    raise SystemExit(error or 'Disconnect/rejoin verification incomplete')
