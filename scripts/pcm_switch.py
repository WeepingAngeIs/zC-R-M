"""One native default-to-alternate switch, captured at the actual bundled mixer output."""
import os
import shutil
import signal
import subprocess
import time
import hashlib
import json
import zipfile
from pathlib import Path
from analyze_pcm_switch import analyze
import battle_smoke as fixture
from pcm_switch_common import *

require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('CRMP_PCM_SWITCH') == 'true', 'Hosted mixed-output fixture only')
OUT = ROOT / 'build/ci/pcm-switch'
SERVER, CLIENT = ROOT / 'run/ci-pcm-switch-server', ROOT / 'run/ci-pcm-switch-client'
OUT.mkdir(parents=True, exist_ok=True)
entry = candidate()
JAR = ROOT / entry['file']
fixture.OUT, fixture.SERVER, fixture.CLIENT = OUT, SERVER, CLIENT
fixture.JAR, fixture.JAR_SHA, fixture.JAR_BYTES, fixture.PRODUCT = JAR, JAR_SHA, JAR_BYTES, SOURCE
processes = []
started = time.monotonic()
GENERATED = ROOT / 'build/generated/pcm-switch'
GENERATED.mkdir(parents=True, exist_ok=True)
WAVE = GENERATED / 'session-mix.wav'
ALSOFT = GENERATED / 'alsoft.conf'


def properties():
    return ['-PcrmpBattleOnly=true', '-PcrmpUiOnly=true', '-PcrmpPcmOutput=true', '-PcrmpPcmSwitch=true', '-PcrmpBattleJar=' + JAR_NAME,
            '-PcrmpBattleServerDir=' + SERVER.name, '-PcrmpBattleClientDir=' + CLIENT.name]


def start(role, task):
    directory = OUT / role
    directory.mkdir(parents=True, exist_ok=True)
    log = (directory / 'process.log').open('w')
    command = ['gradle', '--no-daemon', '-Dorg.gradle.jvmargs=-Xmx768m'] + properties() + [task, '--stacktrace']
    if role == 'client':
        command = ['xvfb-run', '-a', '-s', '-screen 0 1600x1000x24'] + command
    env = dict(os.environ, CRMP_BATTLE_JAR_SHA256=JAR_SHA, CRMP_BATTLE_JAR_SOURCE_COMMIT=SOURCE,
               CRMP_BATTLE_JAR_BYTES=str(JAR_BYTES), CRMP_UI_OUTPUT=str(directory), CRMP_PCM_SWITCH_DIR=str(directory), CRMP_PCM_WAVE=str(WAVE))
    if role == 'client':
        env.update(ALSOFT_DRIVERS='wave', ALSOFT_CONF=str(ALSOFT), ALSOFT_LOGLEVEL='3', ALSOFT_LOGFILE=str(directory / 'openal.log'))
    child = subprocess.Popen(command, stdout=log, stderr=subprocess.STDOUT, start_new_session=True, env=env)
    processes.append((role, child, log))
    return child


def wait_for(predicate, description, timeout=600):
    until = time.monotonic() + timeout
    while time.monotonic() < until:
        if WAVE.exists() and WAVE.stat().st_size > 32 * 1024 * 1024:
            raise RuntimeError('Disposable PCM capture exceeded 32 MiB')
        for role in ('server', 'client'):
            for name in ('failure.json', 'server-failure.json'):
                path = OUT / role / name
                if path.exists():
                    error = OUT / role / 'error.txt'
                    raise RuntimeError(role + ': ' + (error.read_text() if error.exists() else str(read(path))))
        if predicate():
            print('PASS MIXED PCM:', description, flush=True)
            return
        for role, child, _ in processes:
            if child.poll() is not None and (role == 'server' or child.returncode != 0 or not (OUT / role / 'finished.json').exists()):
                raise RuntimeError(role + ' exited before ' + description)
        time.sleep(1)
    raise TimeoutError(description)


def backend_available():
    cache = Path(os.environ.get('GRADLE_USER_HOME', str(Path.home() / '.gradle'))) / 'caches'
    jars = list(cache.rglob('lwjgl-openal-3.3.3-natives-linux.jar'))
    found = []
    for jar in jars:
        with zipfile.ZipFile(jar) as archive:
            for name in archive.namelist():
                if name.endswith('libopenal.so'):
                    raw = archive.read(name)
                    found.append({'native_jar': jar.name, 'jar_sha256': digest(jar), 'native_entry': name,
                                  'native_sha256': hashlib.sha256(raw).hexdigest(), 'wave_writer_present': b'Wave File Writer' in raw})
    unique = {item['native_sha256'] for item in found}
    report = {'success': len(unique) == 1 and all(item['wave_writer_present'] for item in found), 'native_libraries': found,
              'lwjgl_version': '3.3.3', 'existing_tools': {name: shutil.which(name) for name in ('ffmpeg', 'pulseaudio', 'pactl', 'parec')},
              'source_commit': SOURCE, 'harness_commit': os.environ['GITHUB_SHA'], 'run_id': os.environ['GITHUB_RUN_ID'],
              'additional_audio_backend_installed': False, 'screenshot': None,
              'scope': 'Read-only inspection of the already resolved exact Minecraft native library. Runtime device and original PCM must confirm support.'}
    write(OUT / 'backend-preflight.json', report)
    require(report['success'], 'Mixed capture unavailable through the bundled OpenAL Wave File Writer; see exact backend-preflight.json. No new backend installed.')


success, error = False, None
try:
    require(not SERVER.exists() and not CLIENT.exists(), 'Refusing to overwrite a fixture directory')
    deps = [fixture.official_dependency(pin) for pin in fixture.PINS]
    playlist, override = fixture.audio_fixtures(deps[0])
    # Add only an event alias for an already approved, unchanged CC0 Ogg.
    # Source media bytes and the generator remain unchanged.
    alternate_event = {'alternate': {'sounds': [{'name': 'crmp_ci:battle_loop', 'stream': True}]}}
    with zipfile.ZipFile(override, 'a', compression=zipfile.ZIP_STORED) as pack:
        require('assets/crmp_ci/sounds.json' not in pack.namelist(), 'Alternate event already exists')
        pack.writestr('assets/crmp_ci/sounds.json', json.dumps(alternate_event, separators=(',', ':')))
    fixture.setup_files(deps, playlist, override)
    provenance = read(OUT / 'fixture-provenance.json')
    provenance.update(battle_override_sha256=digest(override), alternate_event=alternate_event,
                      alternate_source_sha256=digest(fixture.GENERATED / 'battle_loop.ogg'),
                      alternate_frequency_hz=AFTER_HZ,
                      distinction="Approved original CC0 source reused as the Custom JSON alternate; no battle occurs and no private recording is involved.")
    write(OUT / 'fixture-provenance.json', provenance)
    # This virtual output sink is already bundled with exact Minecraft/LWJGL.
    # No additional audio backend, daemon or replacement library is installed.
    require(not WAVE.exists(), 'Refusing to replace any output capture')
    ALSOFT.write_text('[general]\ndrivers=wave\nchannels=stereo\nsample-type=int16\nfrequency=48000\n'
                      'period_size=512\nperiods=2\nhrtf=false\ndither=false\noutput-limiter=false\n'
                      '[wave]\nfile=' + str(WAVE) + '\n')
    shutil.copyfile(ALSOFT, OUT / 'capture-alsoft.conf')
    with (CLIENT / 'options.txt').open('a') as options:
        for category in ('record', 'weather', 'block', 'hostile', 'neutral', 'player', 'ambient', 'voice'):
            options.write('soundCategory_' + category + ':0.0\n')
    with (OUT / 'probe-compile.log').open('w') as log:
        subprocess.run(['gradle', '--no-daemon', '-Dorg.gradle.jvmargs=-Xmx2G'] + properties()
                       + ['compilePackagedProbeJava', 'processPackagedProbeResources', 'verifyBattleProbeIsolation', '--stacktrace'],
                       stdout=log, stderr=subprocess.STDOUT, check=True, timeout=900)
    backend_available()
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
    connected = read(OUT / 'client/connected.json')
    require(connected['selectedPreset'] == 'auto' and connected['resolvedPreset'] == 'unyielding', 'Default local preset must resolve before preparing alternate JSON')
    with zipfile.ZipFile(JAR) as archive:
        alternate = json.loads(archive.read('presets/cobblemon.json'))
    alternate.update(id='cc0_alternate', name='Approved CC0 alternate', revision=1,
                     tracks={'alternate': {'sound': AFTER_SOUND, 'volume': 1.0}}, audio=None,
                     rules=[{'id': 'ci_alternate_day', 'priority': 100, 'force': True, 'fadeTicks': 0, 'minPlayTicks': 0,
                             'match': {'screen': 'world', 'dimensions': ['minecraft:overworld'], 'biomes': ['minecraft:plains'], 'time': 'day'},
                             'songs': [{'track': 'alternate', 'weight': 1, 'volume': 1.0}]}])
    alternate['settings'].update(contextPollTicks=5, settleTicks=0, minPlayTicks=0, fadeTicks=0, masterVolume=1.0)
    config = CLIENT / 'config/crmp/client.json'
    require(not config.is_symlink(), 'Unexpected linked fixture config')
    temporary = config.with_suffix('.json.prepared')
    temporary.write_text(json.dumps(alternate, indent=2) + '\n'); temporary.replace(config)
    write(OUT / 'alternate-preset.json', alternate)
    write(OUT / 'alternate-preparation.json', {'success': True, 'after_native_default_resolved': True,
          'default_selected': connected['selectedPreset'], 'default_resolved': connected['resolvedPreset'],
          'client_json_sha256': digest(config), 'source_audio_sha256': provenance['alternate_source_sha256'],
          'source_audio': 'Existing approved battle_loop.ogg reused solely as an alternate fixture tone',
          'frequency_hz': AFTER_HZ, 'event': AFTER_SOUND, 'source_bytes_changed': False, 'additional_audio_generated': False,
          'scope': 'One editable custom JSON staged in disposable client; only the subsequent native UI selection activates it.'})
    (OUT / 'client/setup-ready').write_text('One native default-to-custom switch with two distinct existing approved CC0 tones.\n')
    wait_for(lambda: (OUT / 'client/finished.json').exists(), 'native alternate switch and original before/after mixed PCM completed')
    client.wait(timeout=90)
    finished = read(OUT / 'client/finished.json')
    require(client.returncode == 0 and finished['packagedRuntime']['jarSha256'] == JAR_SHA
            and finished['selectedPreset'] == 'custom' and finished['resolvedPreset'] == 'custom'
            and finished['screen'] == 'in_world' and finished['logins'] == 1 and finished['masterVolume'] == 1,
            'Exact native alternate switch did not complete')
    fixture.rcon('stop'); server.wait(timeout=90)
    require(server.returncode == 0 and read(OUT / 'server/server-finished.json').get('success') is True, 'Server completion failed')
    write(OUT / 'saved-selection.json', read(CLIENT / 'config/crmp/preset-selection.json'))
    analyze(OUT, GENERATED, JAR)
    candidate()
    success = True
except Exception as failure:
    error = str(failure)
    print('MIXED PCM FAILED:', error, flush=True)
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
        'scope': 'One native default local to Custom JSON switch, recorded as actual mixed PCM through the existing bundled sink, on unchanged beta.5.',
        'limitations': ['One original short contiguous before/switch/after PCM segment; no battle/portal/rejoin, GUI-size or mute-control matrix rerun.',
                        'Original approved CC0 fixtures only, with fixture-muted non-music effects. No private soundtrack, full Unyielding/FancyMenu stack, physical audio device or human listening claim.',
                        'Bundled software Wave File Writer sink, not a hardware output or OS monitor capture. Source-track bytes and full startup recording are excluded from evidence.'],
    })
if not success:
    raise SystemExit(error or 'Mixed-output verification incomplete')
