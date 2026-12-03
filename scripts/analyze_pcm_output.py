"""Hosted-only analysis of the real OpenAL mix; never substitutes decoder PCM."""
import array
import hashlib
import math
import os
import struct
import subprocess
import sys
import wave
import zipfile
from pcm_output_common import *

RATE = 48000
FRAME_BYTES = 4


def wav_data(raw):
    require(raw[:4] == b'RIFF' and raw[8:12] == b'WAVE', 'Not a completed actual WAVE sink capture')
    cursor, fmt, payload, offset = 12, None, None, None
    while cursor + 8 <= len(raw):
        name, size = struct.unpack_from('<4sI', raw, cursor)
        begin = cursor + 8
        require(begin + size <= len(raw), 'Unfinalized or truncated wave chunk')
        if name == b'fmt ': fmt = raw[begin:begin + size]
        if name == b'data': payload, offset = raw[begin:begin + size], begin
        cursor = begin + size + (size & 1)
    require(fmt is not None and payload is not None, 'Missing wave format or mixed data')
    tag, channels, rate, byte_rate, align, bits = struct.unpack_from('<HHIIHH', fmt)
    if tag == 0xfffe:
        require(len(fmt) >= 40 and fmt[24:40] == bytes.fromhex('0100000000001000800000aa00389b71'), 'Not integer PCM extensible format')
    else:
        require(tag == 1, 'Expected signed integer PCM from actual sink')
    require((channels, rate, byte_rate, align, bits) == (2, RATE, RATE * FRAME_BYTES, FRAME_BYTES, 16), 'Sink ignored exact stereo PCM format')
    require(len(payload) % FRAME_BYTES == 0, 'Partial mixed PCM frame')
    return payload, offset


def channels(raw):
    values = array.array('h'); values.frombytes(raw)
    if sys.byteorder != 'little': values.byteswap()
    return ([v / 32768.0 for v in values[0::2]], [v / 32768.0 for v in values[1::2]])


def stats(samples):
    power = sum(x * x for x in samples) / len(samples)
    return {'rms': math.sqrt(power), 'peak': max(abs(x) for x in samples), 'mean': sum(samples) / len(samples),
            'frames': len(samples), 'clipped_samples': sum(abs(x) >= .999 for x in samples)}


def fraction(samples, hz):
    # Integer-Hz frequencies and exactly one second give an orthogonal,
    # phase-independent sinusoidal least-squares basis, without FFT libraries.
    energy = sum(x * x for x in samples)
    if energy == 0: return 0.0
    step = math.tau * hz / RATE
    cosine = sum(x * math.cos(step * i) for i, x in enumerate(samples))
    sine = sum(x * math.sin(step * i) for i, x in enumerate(samples))
    return min(1.0, max(0.0, 2.0 * (cosine * cosine + sine * sine) / (len(samples) * energy)))


def decode(path):
    result = subprocess.run(['ffmpeg', '-nostdin', '-hide_banner', '-loglevel', 'error', '-i', str(path),
                             '-f', 's16le', '-ar', str(RATE), '-ac', '2', 'pipe:1'],
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=60, check=True)
    require(0 < len(result.stdout) <= RATE * FRAME_BYTES * 30, 'Reference decoder exceeded its bound')
    return result.stdout


def analyze(out, generated, jar):
    require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('CRMP_PCM_OUTPUT') == 'true', 'Hosted waveform analysis only')
    report = {'success': False, 'source_commit': SOURCE, 'harness_commit': os.environ['GITHUB_SHA'],
              'run_id': os.environ['GITHUB_RUN_ID'], 'run_attempt': os.environ['GITHUB_RUN_ATTEMPT'],
              'jar_sha256': JAR_SHA, 'screenshot': None, 'physical_output_or_human_listening': False}
    try:
        trace = read(out / 'client/sound-observations.json')
        require(trace.get('success') is True and not trace.get('error') and trace['device']['requestedDriver'] == 'wave'
                and 'wave' in trace['device']['device'].lower(), 'No successful actual file-writer sink')
        require(trace['overlaps'] == trace['wrongMusic'] == trace['nonMusicSources'] == 0, 'Capture contains unexpected/overlapping sources')
        backend_log = (out / 'client/openal.log').read_text()
        require('Initialized backend "wave"' in backend_log and 'Opening playback device "Wave File Writer"' in backend_log,
                'Actual backend log does not confirm the wave output sink')
        raw_path = generated / 'session-mix.wav'
        require(raw_path.stat().st_size <= 32 * 1024 * 1024, 'Raw mixed output exceeded the bound')
        raw = raw_path.read_bytes(); pcm, data_offset = wav_data(raw)
        bounds = trace['boundaries']
        require(list(bounds) == ['ambient-start', 'ambient-end', 'vanilla-start', 'vanilla-end', 'silence-start', 'silence-end'], 'Missing actual output boundaries')
        absolute = {name: (value['waveBytes'] - data_offset) // FRAME_BYTES for name, value in bounds.items()}
        require(0 <= absolute['ambient-start'] < absolute['ambient-end'] <= absolute['vanilla-start']
                < absolute['vanilla-end'] <= absolute['silence-start'] < absolute['silence-end'] <= len(pcm) // FRAME_BYTES,
                'Nonmonotonic or outside-file mixer boundaries')
        clip_start, clip_end = absolute['ambient-start'], absolute['silence-end']
        require(4.5 <= (clip_end - clip_start) / RATE <= 8.0, 'Expected one bounded short capture')
        report.update(device=trace['device'], sample_rate=RATE, channels=2, sample_bits=16,
                      raw_sink_sha256=hashlib.sha256(raw).hexdigest(), raw_sink_bytes=len(raw),
                      raw_pcm_data_offset=data_offset, raw_capture_frames=len(pcm) // FRAME_BYTES,
                      clip_first_absolute_frame=clip_start, clip_last_absolute_frame_exclusive=clip_end,
                      duration_seconds=(clip_end - clip_start) / RATE, boundary_absolute_frames=absolute,
                      scope='Actual OpenAL final mixed output, captured by the bundled Wave File Writer virtual sink. One contiguous frame range copied unchanged; no resampling, gain change, filtering, replacement, or normalization.')
        provenance = read(out / 'fixture-provenance.json')
        aliases = provenance['aliases']
        require(aliases.index('pewter') == 19 and 165 + 11 * aliases.index('pewter') == EXPECTED_HZ, 'Approved fixture identity changed')
        # This source-verified original contiguous PCM range becomes evidence,
        # including a negative waveform outcome if it is useful for diagnosis.
        # The full capture and source files remain disposable and unuploaded.
        clip_pcm = pcm[clip_start * FRAME_BYTES:clip_end * FRAME_BYTES]
        target = out / 'mixed-output.wav'
        require(not target.exists(), 'Refusing to replace captured evidence')
        with wave.open(str(target), 'wb') as output:
            output.setparams((2, 2, RATE, 0, 'NONE', 'not compressed')); output.writeframes(clip_pcm)
        require(wav_data(target.read_bytes())[0] == clip_pcm, 'Original captured sample bytes changed')
        report.update(safe_cc0_capture=True, captured_file=str(target.relative_to(ROOT)), captured_sha256=digest(target),
                      captured_bytes=target.stat().st_size, captured_pcm_sha256=hashlib.sha256(clip_pcm).hexdigest())
        provenance.update(audio_in_evidence=True, source_fixture_audio_in_evidence=False,
                          audio_evidence_scope='One bounded contiguous CC0 mixed-output PCM capture only; no source MP3/Ogg/ZIP or private media.')
        write(out / 'fixture-provenance.json', provenance)
        fixture_dir = ROOT / 'build/generated/battle-fixture'
        references = {}
        report['reference_comparisons'] = references
        for label, path, hz in [('intended', fixture_dir / 'pewter.mp3', EXPECTED_HZ),
                                ('vanilla', fixture_dir / 'vanilla_probe.ogg', 1100)]:
            decoded = decode(path); values = channels(decoded[RATE * FRAME_BYTES:2 * RATE * FRAME_BYTES])[0]
            tone = fraction(values, hz)
            require(tone >= .995 and stats(values)['rms'] > .001, 'Approved positive reference is not the expected unique tone')
            references[label] = {'input_sha256': digest(path), 'decoded_pcm_sha256': hashlib.sha256(decoded).hexdigest(),
                                 'frequency_hz': hz, 'own_tone_energy_fraction': tone, 'intended_tone_energy_fraction': fraction(values, EXPECTED_HZ),
                                 'license': 'CC0-1.0', 'source_input_uploaded': False}
        # These exact JAR inputs are decoded for comparison only, not played or
        # uploaded. No fallback-switch/default/battle matrix is re-exercised.
        with zipfile.ZipFile(jar) as archive:
            for name in ('explore', 'menu'):
                asset = archive.read('assets/crmp/sounds/' + name + '.ogg')
                path = generated / ('reference-' + name + '.ogg'); path.write_bytes(asset)
                decoded = decode(path)
                values = channels(decoded)[0]
                fractions = []
                for frame in range(RATE // 2, len(values) - RATE + 1, RATE // 2):
                    window = values[frame:frame + RATE]
                    if stats(window)['rms'] > .0001: fractions.append(fraction(window, EXPECTED_HZ))
                require(fractions and max(fractions) < .05, 'Shipped fallback is not sufficiently distinguishable from intended fixture')
                references['shipped_' + name] = {'jar_asset': 'assets/crmp/sounds/' + name + '.ogg',
                    'input_sha256': hashlib.sha256(asset).hexdigest(), 'decoded_pcm_sha256': hashlib.sha256(decoded).hexdigest(),
                    'maximum_intended_tone_energy_fraction': max(fractions), 'reference_windows_compared': len(fractions),
                    'license': 'CC0-1.0', 'source_input_uploaded': False}
        report['reference_comparisons'] = references
        segments = {}
        report['analysis_segments'] = segments
        for label in ('ambient', 'vanilla', 'silence'):
            # Guard both sides against file buffering, mixer update periods and
            # the native listener-gain ramp; keep one exact second untouched.
            first = absolute[label + '-start'] + RATE // 4
            last = first + RATE
            require(last + RATE // 4 <= absolute[label + '-end'], 'Insufficient stable mixed-output interval: ' + label)
            data = pcm[first * FRAME_BYTES:last * FRAME_BYTES]
            per_channel = []
            segments[label] = {'clip_start_frame': first - clip_start, 'frames': RATE,
                               'absolute_start_frame': first, 'raw_pcm_sha256': hashlib.sha256(data).hexdigest(),
                               'channels': per_channel}
            for values in channels(data):
                observed = stats(values)
                observed['intended_tone_energy_fraction'] = fraction(values, EXPECTED_HZ)
                observed['vanilla_tone_energy_fraction'] = fraction(values, 1100)
                other = {alias: fraction(values, 165 + 11 * i) for i, alias in enumerate(aliases) if alias != 'pewter'}
                observed['maximum_other_fixture_energy_fraction'] = max(other.values())
                per_channel.append(observed)
                if label == 'silence':
                    require(observed['rms'] <= 1 / 32768 and observed['peak'] <= 2 / 32768, 'Actual native mute control was not silent')
                else:
                    require(observed['rms'] > .001 and observed['clipped_samples'] == 0
                            and observed['intended_tone_energy_fraction'] >= .995
                            and observed['vanilla_tone_energy_fraction'] < .0001
                            and observed['maximum_other_fixture_energy_fraction'] < .01,
                            'Actual mixed output did not conclusively match the intended unique fixture: ' + label)
        report['analysis_segments'] = segments
        require(trace['vanillaControl']['cancelledByProduction'] and trace['vanillaControl']['suppressionIncrement'] == 1,
                'No production vanilla negative control')
        report.update(success=True, captured_file=str(target.relative_to(ROOT)), captured_sha256=digest(target),
                      captured_bytes=target.stat().st_size, captured_pcm_sha256=hashlib.sha256(clip_pcm).hexdigest(),
                      controls={'vanilla_request': trace['vanillaControl'], 'silence': 'Native Minecraft master volume zero, independently verified in actual mixer PCM'},
                      limitations=['Unique approved synthetic tones establish only this fixture identity, not private recording or full-pack parity.',
                                   'Software mixer output through a bundled virtual file sink; no physical speaker/device or human-listening claim.',
                                   'Non-music effects were fixture-muted throughout; all music decoding, selection and mixing used the unchanged packaged runtime.'])
        provenance.update(audio_in_evidence=True, source_fixture_audio_in_evidence=False,
                          audio_evidence_scope='One bounded contiguous CC0 mixed-output PCM capture only; no source MP3/Ogg/ZIP or private media.')
        write(out / 'fixture-provenance.json', provenance)
    except Exception as error:
        report['error'] = str(error)
    write(out / 'pcm-analysis.json', report)
    require(report['success'], 'Mixed-output analysis failed: ' + str(report.get('error')))
    return report
