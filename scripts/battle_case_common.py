"""Pinned identities and evidence helpers for the hosted native-exit continuation."""
import hashlib
import json
from pathlib import Path, PurePosixPath

ROOT = Path.cwd()
SOURCE = '60128be9aeade136d8dbe5ab55cb435e77d27312'
BASELINE_HARNESS = 'ffb2c421586e55745a22a12b1d67d243087dbff4'
BASELINE_RUN = '46834333650'
BASELINE_ARTIFACT = '15581677880'
JAR_NAME = 'cobblemon-reactive-music-presets-0.1.0-beta.3.jar'
JAR_SHA = 'a35dbe21cc479a8783d5bffcbc52b24e850c4623d5948df02dbac782d8905e80'
JAR_BYTES = 950191
CASES = ('wild-flee', 'pvp-forfeit')
COBBLEMON_SOURCE = 'b79dbcca802e10fb7eda89c568a874f7891a2d28'


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def digest(path):
    require(path.is_file() and not path.is_symlink(), 'Missing or linked evidence: ' + str(path))
    return hashlib.sha256(path.read_bytes()).hexdigest()


def read(path):
    digest(path)
    return json.loads(path.read_text())


def write(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, indent=2) + '\n')


def safe_relative(value):
    require(isinstance(value, str) and value and '\\' not in value, 'Invalid evidence path')
    path = PurePosixPath(value)
    require(not path.is_absolute() and '..' not in path.parts, 'Unsafe evidence path')
    return Path(*path.parts)


def roles(case):
    return ('primary', 'peer') if case == 'pvp-forfeit' else ('primary',)


def checkpoints(case, role):
    common = ['pre-ambient', 'active', 'priority', 'ambient-return']
    if case == 'trainer-forfeit':
        return common + ['forfeit-confirmation']
    if case == 'wild-flee':
        return common + ['run-control', 'walking-away']
    return common + ['interaction-wheel', 'accept-challenge' if role == 'peer' else 'send-challenge'] + (
        [] if role == 'peer' else ['forfeit-confirmation'])
