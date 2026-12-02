"""New native wild-flee and two-client PvP exits on the unchanged beta.3 JAR.

Executed only on the existing standard GitHub-hosted runner. The imported module
contributes dependency/CC0-fixture and disposable RCON helpers, not its completed
wild-victory scenario. No production build, private audio or player worlds export.
"""
import os
from pathlib import Path
import re
import shutil
import signal
import subprocess
import time
import zipfile
import battle_smoke as fixture
from battle_case_common import *

TRAINER_ONLY = os.environ.get('CRMP_TRAINER_ONLY') == 'true'
require(os.environ.get('GITHUB_ACTIONS') == 'true' and (os.environ.get('CRMP_BATTLE_CASES') == 'true' or TRAINER_ONLY),
        'Native cases are restricted to the authorized free hosted path')
OUT = ROOT / 'build/ci/battle-cases'
JAR = ROOT / 'build/libs' / JAR_NAME
OUT.mkdir(parents=True, exist_ok=True)
fixture.OUT = OUT
fixture.JAR = JAR
fixture.JAR_SHA = JAR_SHA
fixture.JAR_BYTES = JAR_BYTES
fixture.PRODUCT = SOURCE
processes = []
case_out = None
case_name = None
directories = {}
started = time.monotonic()
results = []


def trainer_capability(cobblemon):
    # In pinned 1.8.4 the bundled example dialogue still refers to
    # npc.start_battle, but that function is absent from every function provider
    # attached by NPCEntity.asMoLangValue. A new trainer addon/API adapter would
    # be a different integration. Record the gap rather than simulate a battle.
    provider_root = 'com/cobblemon/mod/common/api/molang/function/'
    provider_names = ('NPCMoLangFunctions', 'EntityMoLangFunctions', 'LivingEntityMoLangFunctions')
    with zipfile.ZipFile(cobblemon) as archive:
        providers = []
        for name in provider_names:
            raw = archive.read(provider_root + name + '.class')
            providers.append({'class': name, 'sha256': __import__('hashlib').sha256(raw).hexdigest(),
                              'start_battle_literal_present': b'start_battle' in raw})
        dialogue = archive.read('data/cobblemon/dialogues/npc-example.json').decode()
        example_refers_to_binding = 'start_battle' in dialogue
    available = any(item['start_battle_literal_present'] for item in providers)
    require(example_refers_to_binding, 'Pinned trainer example changed; reassess eligibility')
    require(not available, 'Trainer binding availability differs from the pinned source review; reassess the supported entry point')
    write(OUT / 'trainer-capability.json', {
        'status': 'not exercised: native entry-point gap in the existing fixture', 'supported_by_existing_fixture': False,
        'cobblemon': fixture.PINS[0]['version'], 'modrinth_version': fixture.PINS[0]['modrinth_version'],
        'cobblemon_jar_sha256': fixture.digest(cobblemon), 'source_commit': COBBLEMON_SOURCE,
        'providers_attached_to_npc': providers, 'bundled_example_refers_to_absent_binding': example_refers_to_binding,
        'reason': 'The bundled example requests npc.start_battle; the pinned NPC MoLang providers do not register it. R handles player/Pokemon targets, not NPCs. No trainer integration is included in this fixture.',
        'scope': 'Read-only eligibility check of exact official dependency bytes plus pinned primary-source review; not a trainer battle or audio pass.',
        'screenshot': None, 'visual_scope': 'No screenshot for this nonvisual dependency check',
        'harness_commit': os.environ['GITHUB_SHA'], 'run_id': os.environ['GITHUB_RUN_ID'],
        'source_reference': 'https://gitlab.com/cable-mc/cobblemon/-/tree/' + COBBLEMON_SOURCE + '/common/src/main/kotlin/com/cobblemon/mod/common/api/molang',
        'remaining_input': 'An explicitly identified, compatible trainer integration and its ordinary client entry point; no addon substituted.',
    })


def run_properties():
    return ['-PcrmpBattleOnly=true', '-PcrmpBattleCases=true', '-PcrmpTrainerOnly=' + str(TRAINER_ONLY).lower(), '-PcrmpBattleJar=' + JAR_NAME,
            '-PcrmpBattleServerDir=' + directories['server'].name,
            '-PcrmpBattleClientDir=' + directories['primary'].name,
            '-PcrmpBattlePeerDir=' + directories.get('peer', ROOT / 'run/ci-battle-peer-unused').name]


def start(role, task):
    directory = case_out / role
    directory.mkdir(parents=True, exist_ok=True)
    logfile = (directory / 'process.log').open('w')
    command = ['gradle', '--no-daemon', '-Dorg.gradle.jvmargs=-Xmx768m'] + run_properties() + [task, '--stacktrace']
    if role != 'server':
        command = ['xvfb-run', '-a', '-s', '-screen 0 1024x768x24'] + command
    env = dict(os.environ, CRMP_BATTLE_JAR_SHA256=JAR_SHA, CRMP_BATTLE_JAR_SOURCE_COMMIT=SOURCE,
               CRMP_BATTLE_JAR_BYTES=str(JAR_BYTES), CRMP_CASE=case_name, CRMP_CASE_ROLE=role,
               CRMP_CASE_OUTPUT=str(directory))
    process = subprocess.Popen(command, stdout=logfile, stderr=subprocess.STDOUT, start_new_session=True, env=env)
    processes.append((role, process, logfile))
    return process


def wait_for(predicate, description, timeout=480):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        for role in directories:
            for name in ('failure.json', 'server-failure.json'):
                path = case_out / role / name
                if path.exists():
                    value = read(path)
                    raise RuntimeError(role + ': ' + str(value.get('error', value)))
        if predicate():
            print('PASS NATIVE CASE:', case_name, description, flush=True)
            return
        for role, process, _ in processes:
            code = process.poll()
            if code is not None and (code != 0 or role == 'server' or not (case_out / role / 'finished.json').exists()):
                raise RuntimeError(f'{role} exited before {description}: {code}; see its process.log')
        time.sleep(1)
    raise TimeoutError(description)


def mark_exists(role, name):
    return (case_out / role / (name + '.json')).exists()


def set_biome(biome):
    for _ in range(30):
        result = fixture.rcon('fillbiome -8 96 -64 8 108 16 ' + biome)
        if 'not loaded' not in result.lower():
            require(re.match(r'^[1-9]\d* biome (?:entry/entries|entries|entry) set between ', result),
                    'Bounded context command failed: ' + result)
            return
        time.sleep(1)
    raise TimeoutError('Bounded walking-path biome chunks did not load')


def clean_up():
    for role, process, logfile in reversed(processes):
        if process.poll() is None:
            if role == 'server':
                try:
                    fixture.rcon('stop')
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
    for role, directory in directories.items():
        path = directory / 'logs/latest.log'
        if path.exists():
            target = case_out / role / 'latest.log'
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(path, target)


def run_case(case, deps, playlist, override, setup_extra=None):
    global case_out, case_name, directories, processes
    case_name = case
    case_out = OUT / case
    case_out.mkdir(parents=True, exist_ok=True)
    processes = []
    directories = {role: ROOT / ('run/ci-case-' + case + '-' + role) for role in ('server',) + roles(case)}
    for directory in directories.values():
        require(not directory.exists(), 'Refusing to overwrite a disposable case directory')
    fixture.SERVER = directories['server']
    fixture.CLIENT = directories['primary']
    fixture.OUT = case_out
    fixture.setup_files(deps, playlist, override)
    if setup_extra is not None:
        setup_extra(directories['server'])
    if 'peer' in directories:
        peer = directories['peer']
        peer.mkdir(parents=True)
        for name in ('mods', 'config', 'resourcepacks'):
            shutil.copytree(directories['primary'] / name, peer / name)
        shutil.copyfile(directories['primary'] / 'options.txt', peer / 'options.txt')
    case_started = time.monotonic()
    success = False
    error = None
    try:
        server = start('server', 'runCiBattleServer')
        wait_for(lambda: mark_exists('server', 'server-ready'), 'exact packaged JAR and real Cobblemon server loaded')
        wait_for(lambda: (directories['server'] / 'logs/latest.log').exists() and
                 'Done (' in (directories['server'] / 'logs/latest.log').read_text(errors='replace'), 'server ready')
        for command in ('gamerule doDaylightCycle false', 'gamerule doMobSpawning false', 'time set noon',
                        'weather clear', 'forceload add -16 -80 16 32'):
            fixture.rcon(command)
        set_biome('minecraft:plains')
        fixture.rcon('fill -8 99 -72 8 99 16 minecraft:stone')
        fixture.rcon('fill -8 100 -72 8 106 16 minecraft:air')
        fixture.rcon('setworldspawn 0 100 0')
        clients = {'primary': start('primary', 'runCiBattleClient')}
        if case == 'pvp-forfeit':
            clients['peer'] = start('peer', 'runCiBattlePeer')
        wait_for(lambda: all(mark_exists(role, 'connected') for role in roles(case)), 'all actual clients connected')
        for role in roles(case):
            player = 'CRMPBattle' if role == 'primary' else 'CRMPOpponent'
            fixture.rcon('gamemode survival ' + player)
            fixture.rcon('tp ' + player + (' 0 100 0 0 0' if role == 'primary' else ' 0 100 5 180 0'))
            fixture.rcon('givepokemonother ' + player + ' pikachu level=100 moves=thunderbolt')
        if case == 'wild-flee':
            fixture.rcon('spawnpokemonat 0 100 5 magikarp level=1')
            result = fixture.rcon('tag @e[type=cobblemon:pokemon,x=0,y=100,z=5,distance=..3,limit=1] add crmp_case_fixture')
            require('No entity was found' not in result, 'Actual wild target did not spawn')
            fixture.rcon('data merge entity @e[tag=crmp_case_fixture,limit=1] {NoAI:1b,Silent:1b,PersistenceRequired:1b}')
        elif case == 'trainer-forfeit':
            fixture.rcon('spawnnpcat 0 100 2.5 crmp_ci:trainer 5')
            result = fixture.rcon('tag @e[type=cobblemon:npc,x=0,y=100,z=2.5,distance=..2,limit=1] add crmp_trainer_fixture')
            require('No entity was found' not in result, 'Actual native NPC fixture did not spawn')
            fixture.rcon('data merge entity @e[tag=crmp_trainer_fixture,limit=1] {NoAI:1b,Silent:1b,PersistenceRequired:1b}')
            wait_for(lambda: mark_exists('server', 'trainer-binding-registration') and mark_exists('primary', 'trainer-binding-registration'),
                     'supported exact-version NPC interaction registered on both sides')

        for role in roles(case):
            (case_out / role / 'setup-ready').write_text('Disposable context ready for native player controls.\n')
        wait_for(lambda: all(mark_exists(role, 'active') for role in roles(case)) and mark_exists('server', 'server-battle-started'),
                 'native battle active in every participant and the authoritative registry')
        set_biome('minecraft:beach')
        fixture.rcon('time set midnight')
        for role in roles(case):
            (case_out / role / 'priority-ready').write_text('Nighttime beach context changed during the actual battle.\n')
        wait_for(lambda: all(mark_exists(role, 'finished') for role in roles(case)), 'native exit and fresh ambient return', timeout=600)
        for role, process in clients.items():
            process.wait(timeout=90)
            require(process.returncode == 0, role + ' client exit failed')
            finished = read(case_out / role / 'finished.json')
            require(finished.get('success') is True and finished['packagedRuntime']['jarSha256'] == JAR_SHA,
                    'Missing exact-JAR completion: ' + role)
        ended = read(case_out / 'server/server-battle-ended.json')
        begun = read(case_out / 'server/server-battle-started.json')
        if case == 'trainer-forfeit':
            require(begun.get('isPvN') is True and ended.get('isPvN') is True, 'Not an actual native trainer battle')
            require({actor['type'] for actor in begun.get('nativeActors', [])} == {'PLAYER', 'NPC'}, 'Native trainer actor types differ')
        expected = 'FLED' if case == 'wild-flee' else 'FORFEIT'
        require(ended.get('ended') is True and ended.get('endResult') == expected, 'Unexpected native exit result: ' + str(ended))
        require(ended.get('fled') is True if case == 'wild-flee' else ended.get('forfeited') is True, 'Missing actual native exit flag')
        ids = {role: read(case_out / role / 'active.json')['battleId'] for role in roles(case)}
        require(begun['battleId'] and all(value == begun['battleId'] == ended['battleId'] for value in ids.values()),
                'Actual participant and server battle IDs differ')
        write(case_out / 'battle-identity.json', {
            'success': True, 'case': case, 'end_result': expected, 'server_battle_id': ended['battleId'], 'client_battle_ids': ids,
            'path': 'R, Run, registered forward/sprint movement' if case == 'wild-flee'
                    else 'Registered right-click on native NPC, supported NPC interaction API, native Forfeit and confirmation' if case == 'trainer-forfeit'
                    else 'Two real clients: R, interaction wheel, challenge/accept, Forfeit and confirmation',
            'admin_stop_used': False, 'direct_battle_state_mutation': False, 'screenshot': None,
            'scope': 'Authoritative native registry identity/end result; no screenshot for server-only assertions',
        })
        fixture.rcon('stop')
        server.wait(timeout=90)
        require(server.returncode == 0, 'Dedicated server exit failed')
        success = True
    except Exception as failure:
        error = str(failure)
        print('NATIVE CASE FAILED:', case, error, flush=True)
    finally:
        clean_up()
        result = {'case': case, 'success': success, 'error': error, 'elapsed_seconds': time.monotonic() - case_started,
                  'source_commit': SOURCE, 'harness_commit': os.environ['GITHUB_SHA'], 'run_id': os.environ['GITHUB_RUN_ID'],
                  'run_attempt': os.environ['GITHUB_RUN_ATTEMPT'], 'packaged_jar_sha256': JAR_SHA, 'packaged_jar_bytes': JAR_BYTES,
                  'private_recordings_used': False, 'client_roles': list(roles(case)), 'screenshot': None,
                  'scope': 'New native exit case only; exact packaged CRMP on dedicated server and every client. Prior victory/menu/default checks not rerun.'}
        write(case_out / 'runtime-result.json', result)
        results.append(result)



def main():
    global error
    error = None
    try:
        require(JAR.stat().st_size == JAR_BYTES and digest(JAR) == JAR_SHA, 'Candidate artifact differs')
        deps = [fixture.official_dependency(pin) for pin in fixture.PINS]
        trainer_capability(deps[0])
        playlist, override = fixture.audio_fixtures(deps[0])
        with (OUT / 'probe-compile.log').open('w') as log:
            subprocess.run(['gradle', '--no-daemon', '-Dorg.gradle.jvmargs=-Xmx2G', '-PcrmpBattleOnly=true',
                            '-PcrmpBattleCases=true', '-PcrmpBattleJar=' + JAR_NAME, 'compilePackagedProbeJava',
                            'processPackagedProbeResources', 'verifyBattleProbeIsolation', '--stacktrace'],
                           stdout=log, stderr=subprocess.STDOUT, check=True, timeout=900)
        for case in CASES:
            run_case(case, deps, playlist, override)
    except Exception as failure:
        error = str(failure)
        print('NATIVE CASE BATCH FAILED:', error, flush=True)
    finally:
        write(OUT / 'all-results.json', {
            'success': error is None and len(results) == len(CASES) and all(result['success'] for result in results),
            'error': error, 'cases': results, 'requested_cases': list(CASES), 'trainer_case': 'See trainer-capability.json: existing native entry-point gap',
            'source_commit': SOURCE, 'harness_commit': os.environ['GITHUB_SHA'], 'run_id': os.environ['GITHUB_RUN_ID'],
            'run_attempt': os.environ['GITHUB_RUN_ATTEMPT'], 'packaged_jar_file': JAR_NAME, 'packaged_jar_sha256': JAR_SHA,
            'packaged_jar_bytes': JAR_BYTES, 'rebuilt': False, 'private_recordings_used': False,
            'dependencies': fixture.dependencies, 'minecraft': '1.21.1', 'neoforge': '21.1.249', 'java': '21',
            'elapsed_seconds': time.monotonic() - started, 'audio_device': 'OpenAL null output; no physical or human listening test',
            'reused_run': BASELINE_RUN, 'reused_captures': 43,
            'limitations': ['No private recordings copied, decoded, heard or included; original CC0 fixtures only.',
                            'Exact Unyielding rule data is not evidence of hearing the real private songpack.',
                            'Minimal pinned fixture, not full Unyielding/FancyMenu, Windows or hardware testing.',
                            'Trainer integration not substituted: see exact pinned native entry-point capability record.',
                            'PNG screenshots prove visual/UI context; actual source/channel observations establish audio assertions.'],
        })
    if error or len(results) != len(CASES) or not all(result['success'] for result in results):
        raise SystemExit('The native-exit batch is incomplete; see per-case results and original failure captures.')


if __name__ == "__main__":
    main()
