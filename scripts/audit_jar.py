"""Inspect the exact hosted build artifact, including original audio provenance."""
import hashlib
import json
import os
from pathlib import Path
import sys
import zipfile

out = Path('build/ci')
out.mkdir(parents=True, exist_ok=True)
jars = sorted(Path('build/libs').glob('*.jar'))
if not jars:
    (out / 'archive-audit.json').write_text(json.dumps({'built': False, 'reason': 'No JAR: earlier build failed.'}, indent=2))
    sys.exit(1)
reports = []
for path in jars:
    raw = path.read_bytes()
    with zipfile.ZipFile(path) as jar:
        names = jar.namelist()
        assert len(names) == len(set(names)), 'Duplicate archive entries'
        assert all(not x.startswith('/') and '..' not in Path(x).parts for x in names), 'Unsafe entry path'
        assert not any(x.startswith('dev/anya/crmp/dev/') for x in names), 'CI harness leaked into shipped JAR'
        assert not any(x.endswith(('.exe', '.bat', '.sh', '.dll', '.so')) for x in names), 'Unexpected executable/native file'
        assert not any(x.startswith(('net/minecraft/', 'net/neoforged/', 'com/cobblemon/', 'circuitlord/')) for x in names), 'Third-party implementation bundled'
        assert 'META-INF/neoforge.mods.toml' in names
        assert 'presets/cobblemon.json' in names
        tracks = sorted(x for x in names if x.endswith('.ogg'))
        assert len(tracks) == 8, f'Expected 8 original examples, got {tracks}'
        for track in tracks:
            assert jar.read(track).startswith(b'OggS'), 'Not an Ogg stream: ' + track
        provenance = json.loads(jar.read('EXAMPLE_AUDIO_PROVENANCE.json'))
        assert provenance['original_procedural_audio'] and not provenance['sampled_third_party_audio']
        record = {'file': str(path), 'bytes': len(raw), 'sha256': hashlib.sha256(raw).hexdigest(),
                  'commit': os.environ.get('GITHUB_SHA'), 'run_id': os.environ.get('GITHUB_RUN_ID'),
                  'entries': len(names), 'original_audio': tracks, 'test_harness_excluded': True,
                  'third_party_code_bundled': False, 'crc_error': jar.testzip()}
        assert record['crc_error'] is None
        reports.append(record)
        (out / (path.name + '.sha256')).write_text(record['sha256'] + '  ' + path.name + '\n')
(out / 'archive-audit.json').write_text(json.dumps(reports, indent=2) + '\n')
print(json.dumps(reports, indent=2))
