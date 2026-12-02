"""Only the unfinished native trainer exit, using a pinned supported NPC API binding."""
import hashlib
import io
import json
import os
import subprocess
import time
import zipfile
import battle_cases as native
from trainer_common import *

require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('CRMP_TRAINER_ONLY') == 'true',
        'Trainer launch is restricted to the authorized free hosted fixture')
OUT = ROOT / 'build/ci/battle-cases'
CASE = OUT / 'trainer-forfeit'
JAR = ROOT / 'build/libs' / JAR_NAME
OUT.mkdir(parents=True, exist_ok=True)
started = time.monotonic()


def compiler_libraries(kff):
    """Use only Kotlin libraries inside the exact previously approved KFF JAR."""
    target = native.fixture.GENERATED / 'compile-kotlin'
    target.mkdir(parents=True, exist_ok=True)
    found = []
    def inspect(raw, origin, depth):
        require(len(raw) < 40 * 1024 * 1024 and depth <= 3, 'Unexpected nested compiler library size/depth')
        with zipfile.ZipFile(io.BytesIO(raw)) as archive:
            names = archive.namelist()
            if 'kotlin/Unit.class' in names and 'kotlin/jvm/functions/Function1.class' in names:
                sha = hashlib.sha256(raw).hexdigest()
                (target / (sha + '.jar')).write_bytes(raw)
                found.append({'source': origin, 'sha256': sha, 'bytes': len(raw),
                              'scope': 'Compiler-only Kotlin library extracted from the pinned KFF archive; not exported'})
            elif depth < 3:
                for name in names:
                    if name.endswith('.jar'):
                        entry = archive.getinfo(name)
                        require(entry.file_size < 40 * 1024 * 1024, 'Nested compiler dependency is oversized')
                        inspect(archive.read(name), origin + '!/' + name, depth + 1)
    inspect(kff.read_bytes(), kff.name, 0)
    require(len(found) == 1, 'Expected exactly one pinned Kotlin stdlib providing Unit and Function1')
    write(OUT / 'trainer-compiler-libraries.json', {'success': True, 'kff_sha256': native.fixture.digest(kff), 'libraries': found})


def setup_trainer(server):
    folder = server / 'world/datapacks/crmp-trainer-fixture'
    npc = {
        'names': ['CRMP CI Trainer'], 'resourceIdentifier': 'cobblemon:standard', 'hitbox': 'player',
        'battleConfiguration': {'canChallenge': True}, 'isMovable': False, 'canDespawn': False,
        'autoHealParty': True, 'skill': 0,
        'party': {'type': 'simple', 'pokemon': ['magikarp level=5 moves=splash']},
        'interaction': {'type': 'crmp_ci:trainer_184'},
    }
    write(folder / 'pack.mcmeta', {'pack': {'pack_format': 48, 'description': 'Original disposable CRMP native NPC fixture'}})
    path = folder / 'data/crmp_ci/npcs/trainer.json'
    write(path, npc)
    write(CASE / 'trainer-fixture.json', {
        'npc_class': 'crmp_ci:trainer', 'definition': npc, 'definition_sha256': digest(path),
        'interaction_api': 'NPCInteractConfiguration.Companion.register',
        'battle_api': 'BattleBuilder.INSTANCE.pvn(ServerPlayer, NPCEntity)',
        'binding_source': 'src/trainerBinding/java/dev/anya/crmp/probe/TrainerInteraction.java',
        'binding_source_sha256': digest(ROOT / 'src/trainerBinding/java/dev/anya/crmp/probe/TrainerInteraction.java'),
        'cobblemon_source_commit': COBBLEMON_SOURCE,
        'api_references': [
            'https://gitlab.com/cable-mc/cobblemon/-/blob/' + COBBLEMON_SOURCE + '/common/src/main/kotlin/com/cobblemon/mod/common/api/npc/configuration/NPCInteractConfiguration.kt',
            'https://gitlab.com/cable-mc/cobblemon/-/blob/' + COBBLEMON_SOURCE + '/common/src/main/kotlin/com/cobblemon/mod/common/battles/BattleBuilder.kt',
        ],
        'original_definition': True, 'private_recordings_used': False, 'copied_model_assets': False,
        'scope': 'Newly authorized fixture-owned NPC interaction binding; native Cobblemon model/party/battle engine and normal player right-click. Not added to the production JAR.',
    })


error = None
binding = {'verified': False, 'scope': 'Trainer fixture did not complete'}
try:
    require(JAR.stat().st_size == JAR_BYTES and digest(JAR) == JAR_SHA, 'Exact beta.3 artifact differs')
    deps = [native.fixture.official_dependency(pin) for pin in native.fixture.PINS]
    compiler_libraries(deps[1])
    # The appearance is an existing model in the exact approved dependency,
    # referenced by ID. No private or third-party model bytes are copied.
    with zipfile.ZipFile(deps[0]) as cobblemon:
        appearance = json.loads(cobblemon.read('assets/cobblemon/bedrock/npcs/variations/standard/0_standard_base.json'))
        require(appearance.get('name') == 'cobblemon:standard', 'Pinned native NPC appearance differs')
    playlist, override = native.fixture.audio_fixtures(deps[0])
    with (OUT / 'trainer-probe-compile.log').open('w') as log:
        subprocess.run(['gradle', '--no-daemon', '-Dorg.gradle.jvmargs=-Xmx2G', '-PcrmpBattleOnly=true',
                        '-PcrmpBattleCases=true', '-PcrmpTrainerOnly=true', '-PcrmpBattleJar=' + JAR_NAME,
                        'compilePackagedProbeJava', 'processPackagedProbeResources', 'verifyBattleProbeIsolation', '--stacktrace'],
                       stdout=log, stderr=subprocess.STDOUT, check=True, timeout=900)
    native.run_case('trainer-forfeit', deps, playlist, override, setup_extra=setup_trainer)
    require(len(native.results) == 1 and native.results[0]['success'] is True, 'Native trainer exit did not complete')
    server_binding = read(CASE / 'server/trainer-binding-registration.json')
    client_binding = read(CASE / 'primary/trainer-binding-registration.json')
    invoked = read(CASE / 'server/trainer-binding-invoked.json')
    begun = read(CASE / 'server/server-battle-started.json')
    ended = read(CASE / 'server/server-battle-ended.json')
    active = read(CASE / 'primary/active.json')
    input_record = read(CASE / 'primary/trainer-input.json')
    require(server_binding.get('success') is True and client_binding.get('success') is True, 'Binding registration missing on one side')
    require(invoked.get('success') is True and invoked.get('invocations') == 1
            and invoked.get('nativeNpcInteraction') is True and invoked.get('nativeClientPacketDispatch') is True,
            'Supported binding was not reached once by a normal native NPC interaction packet')
    require(input_record.get('nativeNpcTarget') is True, 'Client did not target an actual native NPC')
    require(invoked['battleId'] == begun['battleId'] == ended['battleId'] == active['battleId'], 'NPC binding/client/server battle identities differ')
    require({actor['type'] for actor in begun.get('nativeActors', [])} == {'PLAYER', 'NPC'}
            and ended.get('isPvN') is True and ended.get('endResult') == 'FORFEIT', 'Missing authoritative native NPC exit')
    binding = {
        'verified': True, 'supported_by_existing_fixture': True, 'cobblemon': '1.8.4+1.21.1',
        'modrinth_version': 'xsVHrAsY', 'cobblemon_source_commit': COBBLEMON_SOURCE,
        'source_commit': SOURCE, 'harness_commit': os.environ['GITHUB_SHA'], 'run_id': os.environ['GITHUB_RUN_ID'],
        'jar_sha256': JAR_SHA, 'battle_id': invoked['battleId'], 'end_result': ended['endResult'],
        'server_registration': server_binding, 'client_registration': client_binding, 'native_interaction': invoked,
        'native_actors': begun['nativeActors'], 'screenshot': None,
        'scope': 'Fixture-owned implementation of the supported pinned NPC interaction registry and pvn API. Actual right-click packet, native NPC actor, engine, soundtrack and Forfeit exit. No direct client battle/music state mutation, administrative stop or production change.',
    }
except Exception as failure:
    error = str(failure)
    print('TRAINER VERIFICATION FAILED:', error, flush=True)
finally:
    write(OUT / 'trainer-binding.json', binding)
    write(OUT / 'all-results.json', {
        'success': error is None and binding['verified'], 'error': error, 'cases': native.results,
        'requested_cases': ['trainer-forfeit'], 'trainer_case': 'Supported exact-version NPC interaction binding and native Forfeit',
        'source_commit': SOURCE, 'harness_commit': os.environ['GITHUB_SHA'], 'run_id': os.environ['GITHUB_RUN_ID'],
        'run_attempt': os.environ['GITHUB_RUN_ATTEMPT'], 'packaged_jar_file': JAR_NAME,
        'packaged_jar_sha256': JAR_SHA, 'packaged_jar_bytes': JAR_BYTES, 'rebuilt': False, 'private_recordings_used': False,
        'dependencies': native.fixture.dependencies, 'minecraft': '1.21.1', 'neoforge': '21.1.249', 'java': '21',
        'elapsed_seconds': time.monotonic() - started, 'audio_device': 'OpenAL null output; no physical or human listening test',
        'reused_run': BASELINE_RUN, 'reused_captures': BASELINE_CAPTURES,
        'limitations': [
            'Only the newly authorized trainer fixture executes. Passing wild, PvP, title/default/reload and focused-test evidence is preserved with its original scope; no completed matrix rerun.',
            'The missing built-in MoLang function remains absent. A fixture-owned public NPC interaction extension calls the supported exact 1.8.4 pvn builder via normal right-click dispatch.',
            'No private soundtrack copied, decoded, heard or exported. Unyielding mappings use original CC0 short audio fixtures.',
            'OpenAL null output and actual channel observations are not human listening or physical speaker/microphone verification.',
            'Not the complete Unyielding/FancyMenu pack or a third-party trainer addon parity test.',
            'Historical early primary PvP pre-ambient/wheel frame limits and prior failed captures remain unchanged. New trainer visual checkpoints wait for completed render frames.',
        ],
    })
if error:
    raise SystemExit(error)
