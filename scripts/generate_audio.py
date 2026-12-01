"""Generate original example ambiences. Run by hosted Gradle; no sampled music.

Every note, rhythm and timbre here is procedural source. The category identifiers
route_111 / rainbow_beach refer to user mapping slots, NOT existing compositions.
"""
import json
import math
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import wave

RATE = 22050
SECONDS = 24
THEMES = {
    'menu': (196.0, [0, 7, 12, 4, 9, 7, 2, 12], 0.075),
    'route_111': (146.832, [0, 7, 3, 10, 5, 12, 7, 2], 0.070),
    'rainbow_beach': (174.614, [0, 9, 7, 12, 4, 14, 9, 7], 0.065),
    'night': (130.813, [0, 7, 10, 5, 2, 12, 7, 3], 0.055),
    'cave': (82.407, [0, 7, 1, 12, 8, 5, 7, 0], 0.050),
    'underwater': (110.0, [0, 5, 9, 12, 7, 14, 9, 5], 0.055),
    'dimension': (123.471, [0, 6, 7, 12, 3, 10, 7, 1], 0.050),
    'explore': (164.814, [0, 4, 9, 7, 12, 2, 7, 9], 0.065),
}


def generate(destination: Path):
    target = destination / 'assets' / 'crmp'
    sounds = target / 'sounds'
    sounds.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as tmp:
        for name, (root, melody, gain) in THEMES.items():
            pcm = bytearray()
            for i in range(RATE * SECONDS):
                t = i / RATE
                step = int(t / 3)
                local = t % 3
                f = root * 2 ** (melody[step % len(melody)] / 12)
                envelope = (1 - math.exp(-local * 3.2)) * math.exp(-local * 1.4)
                bell = (math.sin(math.tau * f * t)
                        + .28 * math.sin(math.tau * f * 2 * t)
                        + .09 * math.sin(math.tau * f * 3 * t)) * envelope
                pad = .25 * math.sin(math.tau * root / 2 * t) * (0.7 + .3 * math.sin(math.tau * t / SECONDS))
                edge = min(1, t / 1.5, (SECONDS - t) / 2.5)
                sample = int(max(-.92, min(.92, (bell + pad) * gain * edge)) * 32767)
                pcm.extend(struct.pack('<h', sample))
            wavpath = Path(tmp) / f'{name}.wav'
            with wave.open(str(wavpath), 'wb') as out:
                out.setparams((1, 2, RATE, 0, 'NONE', 'not compressed'))
                out.writeframes(pcm)
            subprocess.run(['ffmpeg', '-hide_banner', '-loglevel', 'error', '-y', '-i', str(wavpath),
                            '-c:a', 'libvorbis', '-q:a', '3', '-map_metadata', '-1',
                            str(sounds / f'{name}.ogg')], check=True)
    (target / 'sounds.json').write_text(json.dumps({
        name: {'sounds': [{'name': f'crmp:{name}', 'stream': True}]}
        for name in THEMES
    }, indent=2) + '\n', encoding='utf-8')
    provenance = {'generator': 'scripts/generate_audio.py', 'original_procedural_audio': True,
                  'sampled_third_party_audio': False, 'duration_seconds_each': SECONDS,
                  'license': 'CC0-1.0', 'license_file': 'LICENSE-EXAMPLE-AUDIO.txt',
                  'tracks': list(THEMES)}
    (destination / 'EXAMPLE_AUDIO_PROVENANCE.json').write_text(json.dumps(provenance, indent=2) + '\n')


if __name__ == '__main__':
    generate(Path(sys.argv[1]))

