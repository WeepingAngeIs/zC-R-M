"""Inspect the exact hosted build artifact, including original audio provenance."""
import hashlib
import json
import os
from pathlib import Path
import sys
import zipfile
import io
import re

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
        manifest = jar.read('META-INF/MANIFEST.MF').decode('utf-8').replace('\r\n', '\n').replace('\n ', '')
        attributes = dict(line.split(': ', 1) for line in manifest.splitlines() if ': ' in line)
        product_commit = attributes.get('Build-Commit', '')
        assert re.fullmatch(r'[0-9a-f]{40}', product_commit), 'JAR manifest has no valid product source commit'
        if os.environ.get('CRMP_RESUME_PLAYLIST') == 'true':
            reused = json.loads((out / 'reused-baseline.json').read_text())
            assert reused.get('success') and reused['source_commit'] == product_commit
            assert reused['jar_sha256'] == hashlib.sha256(raw).hexdigest() and reused['jar_bytes'] == len(raw), 'Resumed original JAR was modified'
        else:
            assert product_commit == os.environ.get('GITHUB_SHA'), 'JAR belongs to a different build commit'
        assert len(names) == len(set(names)), 'Duplicate archive entries'
        assert all(not x.startswith('/') and '..' not in Path(x).parts for x in names), 'Unsafe entry path'
        assert not any(x.startswith(('dev/anya/crmp/dev/', 'dev/anya/crmp/probe/')) for x in names), 'CI harness leaked into shipped JAR'
        assert not any(x.endswith(('.exe', '.bat', '.sh', '.dll', '.so')) for x in names), 'Unexpected executable/native file'
        assert not any(x.startswith(('net/minecraft/', 'net/neoforged/', 'com/cobblemon/', 'circuitlord/')) for x in names), 'Third-party implementation bundled'
        assert not any(x.lower().endswith(('.mp3', '.wav', '.zip')) for x in names), 'Private/fixture soundtrack payload leaked into JAR'
        nested = [x for x in names if x.startswith('META-INF/jarjar/') and x.endswith('.jar')]
        assert len(nested) == 1 and 'jlayer' in nested[0].lower(), 'Expected only the pinned licensed MP3 decoder'
        nested_bytes = jar.read(nested[0])
        with zipfile.ZipFile(io.BytesIO(nested_bytes)) as decoder:
            assert decoder.testzip() is None, 'Nested decoder CRC failure'
            assert any(x.startswith('javazoom/jl/decoder/') and x.endswith('.class') for x in decoder.namelist())
            assert not any(x.lower().endswith(('.mp3', '.ogg', '.wav', '.exe', '.dll', '.so')) for x in decoder.namelist())
        decoder_sources = [x for x in names if x.startswith('META-INF/licenses/jlayer/source/') and x.endswith('.jar')]
        assert len(decoder_sources) == 1, 'Matching LGPL decoder sources are missing'
        with zipfile.ZipFile(io.BytesIO(jar.read(decoder_sources[0]))) as sources:
            assert sources.testzip() is None
            assert any(x.endswith('.java') for x in sources.namelist())
            assert not any(x.lower().endswith(('.mp3', '.ogg', '.wav', '.exe', '.dll', '.so')) for x in sources.namelist())
        assert any(x.startswith('META-INF/licenses/jlayer/NOTICE') for x in names)
        assert any(x.startswith('META-INF/licenses/jlayer/LGPL-2.1') for x in names)
        assert 'LICENSE-EXAMPLE-AUDIO.txt' in names
        assert 'META-INF/neoforge.mods.toml' in names
        assert 'presets/cobblemon.json' in names
        tracks = sorted(x for x in names if x.endswith('.ogg'))
        assert len(tracks) == 8, f'Expected 8 original examples, got {tracks}'
        for track in tracks:
            assert jar.read(track).startswith(b'OggS'), 'Not an Ogg stream: ' + track
        provenance = json.loads(jar.read('EXAMPLE_AUDIO_PROVENANCE.json'))
        assert provenance['original_procedural_audio'] and not provenance['sampled_third_party_audio']
        assert provenance['license'] == 'CC0-1.0'
        record = {'file': str(path), 'bytes': len(raw), 'sha256': hashlib.sha256(raw).hexdigest(),
                  'commit': product_commit, 'source_commit': product_commit,
                  'audit_commit': os.environ.get('GITHUB_SHA'), 'run_id': os.environ.get('GITHUB_RUN_ID'),
                  'audit_run_id': os.environ.get('GITHUB_RUN_ID'),
                  'entries': len(names), 'original_audio': tracks, 'test_harness_excluded': True,
                  'third_party_code_bundled': True,
                  'licensed_decoder': {'coordinate': 'javazoom:jlayer:1.0.1', 'path': nested[0],
                      'sha256': hashlib.sha256(nested_bytes).hexdigest(), 'license': 'LGPL-2.1-or-later',
                      'matching_source_archive': decoder_sources[0]},
                  'private_recordings_bundled': False, 'example_audio_license': 'CC0-1.0',
                  'crc_error': jar.testzip()}
        assert record['crc_error'] is None
        reports.append(record)
        (out / (path.name + '.sha256')).write_text(record['sha256'] + '  ' + path.name + '\n')
(out / 'archive-audit.json').write_text(json.dumps(reports, indent=2) + '\n')
print(json.dumps(reports, indent=2))

