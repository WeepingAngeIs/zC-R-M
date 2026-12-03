"""Hosted-only before/after waveform identity across one native preset choice."""
import hashlib
import os
import wave
import zipfile
from analyze_pcm_output import wav_data, channels, stats, fraction, decode, RATE, FRAME_BYTES
from pcm_switch_common import *


def analyze(out, generated, jar):
    require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('CRMP_PCM_SWITCH') == 'true', 'Hosted switch waveform analysis only')
    report = {'success': False, 'source_commit': SOURCE, 'harness_commit': os.environ['GITHUB_SHA'],
              'run_id': os.environ['GITHUB_RUN_ID'], 'run_attempt': os.environ['GITHUB_RUN_ATTEMPT'],
              'jar_sha256': JAR_SHA, 'screenshot': None, 'physical_output_or_human_listening': False}
    try:
        trace = read(out / 'client/sound-observations.json')
        require(trace['success'] and not trace.get('error') and trace['device']['device'] == 'Wave File Writer'
                and trace['device']['requestedDriver'] == 'wave', 'No actual successful wave output')
        require(trace['overlaps'] == trace['wrongMusic'] == trace['nonMusicSources'] == trace['oldAfterAlternate'] == 0,
                'Unexpected, doubled or stale music during native switch')
        log = (out / 'client/openal.log').read_text()
        require('Initialized backend "wave"' in log and 'Opening playback device "Wave File Writer"' in log, 'Wrong actual backend')
        clicks = [i for i in trace['inputs'] if i['type'] == 'native screen mouse press/release']
        require(sum(i['value'] == 'Custom JSON' and i['handled'] for i in clicks) == 1
                and not any(i['value'] in ('Automatic', 'Unyielding (local ZIP)', 'Standalone fallback', 'Server preset') for i in clicks),
                'Expected exactly one native alternate choice, with no fallback choice')
        require(0 <= trace['choiceTick'] <= trace['firstAlternateTick'] <= trace['choiceTick'] + 100, 'Wrong source handoff order')
        sources = [e for e in trace['events'] if e['kind'] == 'music-source' and e['sound'] in (BEFORE_SOUND, AFTER_SOUND)]
        require(sum(e['sound'] == BEFORE_SOUND for e in sources) == 1
                and sum(e['sound'] == AFTER_SOUND for e in sources) == 1, 'Expected one actual source per side of this short switch')
        raw_path = generated / 'session-mix.wav'
        require(raw_path.stat().st_size <= 32 * 1024 * 1024, 'Raw sink exceeds bound')
        raw = raw_path.read_bytes(); pcm, offset = wav_data(raw)
        bounds = trace['boundaries']
        require(list(bounds) == ['before-start', 'before-end', 'choice', 'after-start', 'after-end'], 'Incomplete switch capture boundaries')
        absolute = {name: (value['waveBytes'] - offset) // FRAME_BYTES for name, value in bounds.items()}
        require(0 <= absolute['before-start'] < absolute['before-end'] <= absolute['choice']
                <= absolute['after-start'] < absolute['after-end'] <= len(pcm) // FRAME_BYTES, 'Invalid captured frame ordering')
        first, last = absolute['before-start'], absolute['after-end']
        duration = (last - first) / RATE
        require(3.0 <= duration <= 15.0, 'Expected one short original switch segment')
        provenance = read(out / 'fixture-provenance.json')
        require(provenance['recordings_license'] == 'CC0-1.0' and not provenance['private_recordings_used']
                and provenance['aliases'].index('pewter') == 19 and provenance['alternate_frequency_hz'] == AFTER_HZ,
                'Wrong approved source provenance')
        clip = pcm[first * FRAME_BYTES:last * FRAME_BYTES]
        target = out / 'switch-output.wav'
        require(not target.exists(), 'Refusing to replace original evidence')
        with wave.open(str(target), 'wb') as output:
            output.setparams((2, 2, RATE, 0, 'NONE', 'not compressed')); output.writeframes(clip)
        require(wav_data(target.read_bytes())[0] == clip, 'Original captured sample bytes changed')
        report.update(safe_cc0_capture=True, captured_file=str(target.relative_to(ROOT)), captured_sha256=digest(target),
                      captured_bytes=target.stat().st_size, captured_pcm_sha256=hashlib.sha256(clip).hexdigest(),
                      sample_rate=RATE, channels=2, sample_bits=16, duration_seconds=duration,
                      raw_sink_sha256=hashlib.sha256(raw).hexdigest(), raw_sink_bytes=len(raw), raw_pcm_data_offset=offset,
                      clip_first_absolute_frame=first, clip_last_absolute_frame_exclusive=last, boundary_absolute_frames=absolute,
                      device=trace['device'], native_choice_tick=trace['choiceTick'], first_alternate_tick=trace['firstAlternateTick'],
                      scope='One contiguous actual final-mixer PCM range across native UI input; samples unchanged, standard WAVE framing only.')
        provenance.update(audio_in_evidence=True, source_fixture_audio_in_evidence=False,
                          audio_evidence_scope='One short original native-switch PCM segment; source recordings and full startup capture excluded.')
        write(out / 'fixture-provenance.json', provenance)
        references = {}; report['reference_comparisons'] = references
        fixture = ROOT / 'build/generated/battle-fixture'
        for label, path, hz in [('before', fixture / 'pewter.mp3', BEFORE_HZ), ('after', fixture / 'battle_loop.ogg', AFTER_HZ)]:
            decoded = decode(path); values = channels(decoded[RATE * FRAME_BYTES:2 * RATE * FRAME_BYTES])[0]
            fit = fraction(values, hz)
            require(fit >= .995 and stats(values)['rms'] > .001, 'Approved source identity differs: ' + label)
            references[label] = {'input_sha256': digest(path), 'decoded_pcm_sha256': hashlib.sha256(decoded).hexdigest(),
                                 'frequency_hz': hz, 'own_tone_energy_fraction': fit, 'license': 'CC0-1.0', 'source_input_uploaded': False}
        require(references['after']['input_sha256'] == provenance['alternate_source_sha256'], 'Alternate source bytes changed')
        with zipfile.ZipFile(jar) as archive:
            for name in ('explore', 'menu'):
                asset = archive.read('assets/crmp/sounds/' + name + '.ogg')
                path = generated / ('reference-' + name + '.ogg'); path.write_bytes(asset)
                decoded = decode(path); values = channels(decoded)[0]
                fits = {str(hz): [] for hz in (BEFORE_HZ, AFTER_HZ)}
                for frame in range(RATE // 2, len(values) - RATE + 1, RATE // 2):
                    window = values[frame:frame + RATE]
                    if stats(window)['rms'] > .0001:
                        for hz in (BEFORE_HZ, AFTER_HZ): fits[str(hz)].append(fraction(window, hz))
                maxima = {hz: max(v) for hz, v in fits.items()}
                require(all(v < .5 for v in maxima.values()), 'Shipped reference cannot be distinguished from selected fixture')
                references['shipped_' + name] = {'jar_asset': 'assets/crmp/sounds/' + name + '.ogg',
                    'input_sha256': hashlib.sha256(asset).hexdigest(), 'decoded_pcm_sha256': hashlib.sha256(decoded).hexdigest(),
                    'maximum_tone_energy_fractions': maxima, 'reference_windows_compared': len(fits[str(BEFORE_HZ)]),
                    'license': 'CC0-1.0', 'source_input_uploaded': False}
        segments = {}; report['analysis_segments'] = segments
        for label, expected, other in [('before', BEFORE_HZ, AFTER_HZ), ('after', AFTER_HZ, BEFORE_HZ)]:
            begin = absolute[label + '-start'] + RATE // 4; end = begin + RATE
            require(end + RATE // 4 <= absolute[label + '-end'], 'Insufficient stable original window: ' + label)
            data = pcm[begin * FRAME_BYTES:end * FRAME_BYTES]; results = []
            segments[label] = {'clip_start_frame': begin - first, 'absolute_start_frame': begin, 'frames': RATE,
                               'raw_pcm_sha256': hashlib.sha256(data).hexdigest(), 'expected_frequency_hz': expected, 'channels': results}
            for values in channels(data):
                value = stats(values); results.append(value)
                value.update(expected_tone_energy_fraction=fraction(values, expected),
                             other_preset_tone_energy_fraction=fraction(values, other), vanilla_tone_energy_fraction=fraction(values, 1100))
                require(value['rms'] > .001 and value['clipped_samples'] == 0 and value['expected_tone_energy_fraction'] >= .995
                        and value['other_preset_tone_energy_fraction'] < .0001 and value['vanilla_tone_energy_fraction'] < .0001,
                        'Actual mixed samples do not identify the intended exclusive preset: ' + label)
        report.update(success=True, controls={'native_custom_clicks': 1, 'actual_sources': sources,
                      'overlap_samples': trace['overlaps'], 'wrong_sources': trace['wrongMusic'], 'stale_after_alternate': trace['oldAfterAlternate']},
                      limitations=['Approved synthetic default and custom alternate only; no private soundtrack or full-pack parity.',
                                   'Actual bundled software mixer output, not physical speakers or subjective listening.',
                                   'Before/after waveform identity is conclusive for the fixture; overlap/stale/vanilla exclusion across the handoff uses actual source events and sound-executor telemetry.',
                                   'Non-music effects fixture-muted. Earlier silence/vanilla/default and battle/portal/rejoin matrices retained, not rerun.'])
    except Exception as error:
        report['error'] = str(error)
    write(out / 'pcm-analysis.json', report)
    require(report['success'], 'Native-switch mixed-output analysis failed: ' + str(report.get('error')))
    return report
