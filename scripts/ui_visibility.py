"""New in-world UI case only; all compilation and Minecraft execution stay hosted."""
import os
import shutil
import signal
import subprocess
import time
import zipfile
import battle_smoke as fixture
from ui_common import *

require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('CRMP_UI_ONLY') == 'true', 'Hosted UI fixture only')
OUT = ROOT / 'build/ci/ui'
SERVER, CLIENT = ROOT / 'run/ci-ui-server', ROOT / 'run/ci-ui-client'
OUT.mkdir(parents=True, exist_ok=True)
entry = candidate()
JAR, JAR_SHA, JAR_BYTES = ROOT / entry['file'], entry['sha256'], entry['bytes']
fixture.OUT, fixture.SERVER, fixture.CLIENT = OUT, SERVER, CLIENT
fixture.JAR, fixture.JAR_SHA, fixture.JAR_BYTES, fixture.PRODUCT = JAR, JAR_SHA, JAR_BYTES, SOURCE
processes = []
started = time.monotonic()


def properties():
    return ['-PcrmpBattleOnly=true', '-PcrmpUiOnly=true', '-PcrmpBattleJar=' + JAR_NAME,
            '-PcrmpBattleServerDir=' + SERVER.name, '-PcrmpBattleClientDir=' + CLIENT.name]


def start(role, task):
    directory = OUT / role
    directory.mkdir(parents=True, exist_ok=True)
    log = (directory / 'process.log').open('w')
    command = ['gradle', '--no-daemon', '-Dorg.gradle.jvmargs=-Xmx768m'] + properties() + [task, '--stacktrace']
    if role == 'client':
        command = ['xvfb-run', '-a', '-s', '-screen 0 1600x1000x24'] + command
    env = dict(os.environ, CRMP_BATTLE_JAR_SHA256=JAR_SHA, CRMP_BATTLE_JAR_SOURCE_COMMIT=SOURCE,
               CRMP_BATTLE_JAR_BYTES=str(JAR_BYTES), CRMP_UI_OUTPUT=str(directory))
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
            print('PASS UI:', description, flush=True)
            return
        for role, child, _ in processes:
            if child.poll() is not None and (role == 'server' or child.returncode != 0 or not (OUT / role / 'finished.json').exists()):
                raise RuntimeError(role + ' exited before ' + description)
        time.sleep(1)
    raise TimeoutError(description)


success, error = False, None
try:
    require(not SERVER.exists() and not CLIENT.exists(), 'Refusing to overwrite a fixture directory')
    old_jar = ROOT / 'build/reuse/ui-baseline/build/libs' / BASE_JAR
    with zipfile.ZipFile(old_jar) as old, zipfile.ZipFile(JAR) as new:
        names = ['dev/anya/crmp/client/ClientRuntime.class', 'dev/anya/crmp/client/TransitionGate.class']
        same = {name: old.read(name) == new.read(name) for name in names}
        require(all(same.values()), 'Verified portal playback bytecode changed')
        write(OUT / 'preserved-playback.json', {'success': True, 'unchanged_classes': same,
              'prior_source': BASE_SOURCE, 'prior_run': BASE_RUN, 'source_commit': SOURCE,
              'jar_sha256': JAR_SHA, 'scope': 'Byte-for-byte equality with verified beta.4 playback classes; no portal rerun', 'screenshot': None})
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
    (OUT / 'client/setup-ready').write_text('Bounded original UI visibility scene ready.\n')
    wait_for(lambda: (OUT / 'client/finished.json').exists(), 'native normal and compact configuration UI completed')
    client.wait(timeout=90)
    require(client.returncode == 0 and read(OUT / 'client/finished.json')['packagedRuntime']['jarSha256'] == JAR_SHA, 'Client completion/identity failed')
    fixture.rcon('stop'); server.wait(timeout=90)
    require(server.returncode == 0 and read(OUT / 'server/server-finished.json').get('success') is True, 'Server completion failed')
    success = True
except Exception as failure:
    error = str(failure)
    print('UI VISIBILITY FAILED:', error, flush=True)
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
        'scope': 'Only CRMP in-world configuration, native Mods/Config and mouse/keyboard controls, normal and compact rendered GUI; exact packaged client/server.',
        'limitations': ['Portal pass remains beta.4; its production playback bytecode is unchanged. No portal or battle rerun.',
                        'Trainer/wild/PvP and prior default/reload tests retain their original candidate and run scope.',
                        'No private soundtrack, full Unyielding/FancyMenu stack, human listening, physical audio output, or disconnect/rejoin test.',
                        'Out-of-world configuration, vanilla and other mods screens were not changed or audited.'],
    })
if not success:
    raise SystemExit(error or 'UI verification incomplete')
