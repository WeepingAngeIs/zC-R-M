"""Read-only hosted inspection of the actual Minecraft PCM ownership bytecode."""
import json
import os
from pathlib import Path
import subprocess

if os.environ.get('GITHUB_ACTIONS') != 'true':
    raise SystemExit('PCM ownership inspection runs only in hosted CI.')

classpath = os.environ.get('CRMP_PCM_CLASSPATH')
if not classpath:
    raise SystemExit('Missing resolved Minecraft compile classpath.')

observations = []
for name in ('com.mojang.blaze3d.audio.SoundBuffer', 'com.mojang.blaze3d.audio.Channel'):
    result = subprocess.run(['javap', '-c', '-p', '-classpath', classpath, name],
                            check=True, text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    lines = result.stdout.splitlines()
    matching = [index for index, line in enumerate(lines)
                if any(token in line for token in ('memFree', 'SoundBuffer.', 'AudioStream.read', 'getAlBuffer', 'releaseAlBuffer'))]
    selected = set()
    for index in matching:
        selected.update(range(max(0, index - 9), min(len(lines), index + 10)))
    snippets = [{'javap_line': index + 1, 'instruction': lines[index]} for index in sorted(selected)]
    observations.append({
        'class': name, 'contains_memFree': 'memFree' in result.stdout,
        'contains_SoundBuffer_call': 'SoundBuffer.' in result.stdout,
        'snippets': snippets,
    })

output = Path('build/ci/pcm-ownership.json')
output.parent.mkdir(parents=True, exist_ok=True)
output.write_text(json.dumps({
    'source_commit': os.environ.get('GITHUB_SHA'),
    'run_id': os.environ.get('GITHUB_RUN_ID'),
    'minecraft': '1.21.1', 'neoforge': '21.1.249',
    'method': 'javap -c -p against the exact Gradle-resolved Minecraft compile classpath in this run',
    'pcm_allocation': 'GC-managed direct ByteBuffer, matching the official NeoForge 1.21.1 AudioStream example',
    'observations': observations,
    'screenshot': None,
    'scope': 'Read-only implementation evidence. The packaged runtime exercises streaming and cleanup separately.',
}, indent=2) + '\n')
print('PCM ownership evidence:', output)
for observation in observations:
    print(observation['class'], 'explicit_memFree=', observation['contains_memFree'])
if any(observation['contains_memFree'] for observation in observations):
    raise SystemExit('Minecraft explicitly frees a buffer; review ownership before shipping the GC-managed PCM stream.')
