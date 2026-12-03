# Verification scope

## Exact beta.5 native preset switch with mixed PCM — passed

Run [47081991797](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/47081991797), attempt 1, passed on standard free GitHub-hosted `ubuntu-24.04`. Executed observer commit: **`9fee9192fb4dff9a38d1f13f74280831e4f23c19`**, tree `3daaba1105de96677989782922e3572d179b868a`. This is a later documentation-only record, not another executed run. Reconciliation found no active job or equivalent mixed-PCM switching proof: run 47018236449 proved default output, and run 46951028324 proved native switching through telemetry only. Both remain retained.

The candidate remains unchanged: **`cobblemon-reactive-music-presets-0.1.0-beta.5.jar`**, **951207 bytes**, SHA-256 **`8563feffb12b99e8fd503e1c241afe7e00781777074b63eacbfdecfefdef2291`**, product/build commit **`350c83ff9ea3bbd3caf153997db3941fbf85f352`**. Both real client and dedicated server loaded this packaged JAR. The MP3 decoder came from its jarJar payload; production development classes and external JLayer were excluded. Only the separate observer was compiled.

Actual runtime: **Minecraft 1.21.1 / NeoForge 21.1.249 / Java 21.0.13.1+2-LTS / Cobblemon 1.8.4+1.21.1 / KFF 5.13.0**. Approved dependency sizes and hashes were verified against live official metadata. Cobblemon SHA-256: `89306baca7b4332fc4dcc448507b45ca0133254c70f77990a63c500ed9a7b863`; KFF SHA-256: `1aa52c3e992d8ee4d1b9e9bdb0c62bf7ad03845195136d63f312ade6f30809de`. No product or dependency was upgraded.

### One native choice, different actual output

The actual user path was **Escape → Mods → search Reactive → CRMP row → Config → Custom JSON once → Done → Escape → Escape → gameplay**. The observer used native keyboard/mouse dispatch, not a production preset setter or direct button callback. The initial automatic selection resolved normally to the synthetic local `unyielding` preset. After that resolution, the disposable client received a custom JSON selecting `crmp_ci:alternate`; the native click activated it. This event is a metadata alias for the already approved, unchanged 880 Hz `battle_loop.ogg` fixture. It is an alternate ambient preset, not a battle or Standalone fallback choice. No new source recording or private media was introduced.

| Observed event | Client tick and actual state |
|---|---|
| One normal login | 107; daytime Overworld plains, time 6000 |
| Default actual music source | 139; `crmp_local:pewter`, owner 4 / source 1, approved 374 Hz fixture |
| Continuous monitoring armed | 158 |
| Native Config / Custom JSON click | 212 / 218; exactly one preset-selection click |
| Alternate actual music source | 220; `crmp_ci:alternate` resolves to `crmp_ci:battle_loop`, owner 5 / source 2 |
| Return to gameplay | 229; same biome/time |
| Final observation | 254; same alternate source still playing, gain 1.0 |

Native persistence was read back as `mode=custom`, `explicit=true`, `schemaVersion=1`, `migratedBeta1=false`. Final diagnostics identify `selectedPreset=custom`, `resolvedPreset=custom`, rule `ci_alternate_day`, with zero downloads, resource reloads, MP3 failures or validation errors. Master volume and listener gain remained 1.0; no mute/control matrix was repeated.

The existing bundled **OpenAL Soft 1.23.1 Wave File Writer**, corroborated by its actual device query and backend log, captured the final mixed output. No daemon or replacement audio backend was installed. Only non-music effects were fixture-muted. The artifact contains **one original contiguous 4.5866667-second stereo 48 kHz signed 16-bit PCM segment**, **880684 bytes**, SHA-256 **`58e110109dee6a6b48db608d664c839c9dbfbc056a8b24c1505366f7beeb1ad8`**. It copies raw frames `[715776, 935936)` unchanged with a standard WAVE header. PCM payload SHA-256: `53d7494644dce6279386615fd41b271eaade43f57b9c48df115c5ff743697148`. There was no filtering, concatenation, gain editing or resampling.

Hosted analysis used original one-second before/after windows with 250 ms boundary guards; both stereo channels agree:

| Actual output | Intended-frequency energy | RMS relative to full scale | Other-preset energy | Vanilla 1100 Hz energy |
|---|---:|---:|---:|---:|
| Before native choice: 374 Hz | 99.9991285% | 0.00709505 | 4.12 × 10^-12 | 2.76 × 10^-10 |
| After native choice: 880 Hz | 99.9620455% | 0.00750669 | 9.67 × 10^-11 | 1.01 × 10^-9 |

There was no clipping. The reference fixture bytes/decoded samples and original window hashes are recorded in `pcm-analysis.json`. Across 46 windows of each exact shipped reference, fallback `explore.ogg` had maximum fitted 374/880 Hz energy fractions 0.00021759 / 0.000001841; `menu.ogg` maxima were 0.00015148 / 0.00135828, clearly different from the actual output. These references were decoded for comparison only, not played as additional scenarios or uploaded.

The frozen sound-executor trace has **198 observations**, **0 overlaps, 0 wrong music, 0 non-music sources and 0 old-preset sources after the alternate started**. Exactly one actual source started for each preset in this check. Pre-join menu activity is outside the armed world scope. Before/after identity is actual PCM evidence; continuous handoff exclusivity relies on native source events and OpenAL telemetry, not an absolute sub-sample overlap claim. The earlier silence/vanilla calibration remains retained with its original run; it was not repeated.

### Original evidence and scope

One consolidated artifact, [**crmp-evidence-47081991797-1**](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/47081991797/artifacts/15706657604), contains the exact JAR, original audit, bounded PCM, hosted waveform analysis, raw channel/input observations, saved selection, logs and **103 original PNGs: 3 new, 100 retained byte-for-byte**. ZIP size **18997313 bytes**, SHA-256 **`014bb6d3cc58b620dc081fcfc9fe26173bf92d57fd38d1bd8afcbd92da843131`**. The index reports `runtime_success=true`, `captured_pcm_verified=true`, `retained_pcm_verified=true`, `upload_scope_safe=true`, no problems and **749** checked evidence files. The only separate audio payloads are the requested switch segment and the exact prior default-only PCM, SHA-256 `f6ed6fb2268db17cf566ac49524db3887461a7c657fd26060f9e2abad8e2e84c`. Source MP3/Ogg/ZIP inputs, full startup audio, worlds, player files, dependency binaries and private recordings are excluded.

All three new captures are unmodified 1280×720 original framebuffers, GUI scale 2, after three completed render frames. They were visually reviewed unchanged. Native offline-chat warnings and startup toasts remain visible; the real preset controls, world behind them and post-choice custom-preset message are readable. Each PNG has paired run/commit/JAR/context JSON under `build/ci/pcm-switch/client/screenshots/`.

| Original capture | Tick / scenario | SHA-256 |
|---|---|---|
| `before-switch.png` | 160; default synthetic local preset in gameplay | `9dbaba17f3b1719ed30f32d5bc70dd7e50ddc7096061da4643a2d9bdee306bc3` |
| `switch-control.png` | 217; actual Custom JSON control before selection | `999f7275ce7b5fdf693028d12e2c129abede4254bfd5332dfafe02a6f17d5942` |
| `after-switch.png` | 232; returned gameplay with custom-preset message | `f04e5420e2b88303b40a679946fa4e14941caf9bcc50964bb4d2b6593e405490` |

Screenshots establish rendered context, not sound. `pcm-analysis.json` (SHA-256 `e33835a5ba5e9a5a08cf6626a7b07dbd4bb795ba89432e0e34cc404b6b7c5a20`) and `client/sound-observations.json` (SHA-256 `527b3a8ccf1f9caa32bf51966c9bcd962aceac0eef77e73a4c2a361df00e949d`) have **no screenshot**; they substantiate waveform and continuous channel assertions.

This closes the distinct native preset-switch software-output gap using approved original CC0 fixtures. Physical speakers, subjective listening, private soundtrack and full Unyielding/FancyMenu parity remain unverified. Earlier battle/portal/rejoin/default-control and GUI-size matrices were retained without reruns, with their actual candidate scopes. All compilation, audio generation, Minecraft execution and waveform analysis ran only on the approved standard free hosted fixture. No product changes, local/TEST/live runs, user-environment installations, paid runners, merge or release occurred.

## Exact beta.5 actual mixed PCM output — passed

Run [47018236449](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/47018236449), attempt 1, completed successfully on the standard free GitHub-hosted `ubuntu-24.04` runner. Executed observer commit: **`83ad2b32fdec3b0a4e01887bd2e61e8633cc1cc6`**, tree `2e9245e176e3f265f563becdca793867ea7cfffa`. This section is a later documentation-only record, not another build or executed test.

The exact reused candidate remains **`cobblemon-reactive-music-presets-0.1.0-beta.5.jar`**, **951207 bytes**, SHA-256 **`8563feffb12b99e8fd503e1c241afe7e00781777074b63eacbfdecfefdef2291`**, product/build commit **`350c83ff9ea3bbd3caf153997db3941fbf85f352`**. Both actual client and dedicated server loaded this unchanged packaged JAR. The decoder came from its jarJar payload; production source classes and an external JLayer were excluded from the runtime classpath. Only the separate hosted observer was compiled.

Actual runtime: **Minecraft 1.21.1 / NeoForge 21.1.249 / Java 21.0.13.1+2-LTS / Cobblemon 1.8.4+1.21.1 / KFF 5.13.0**. The two approved dependency binaries were verified against live official metadata and their exact sizes/hashes. Cobblemon SHA-256: `89306baca7b4332fc4dcc448507b45ca0133254c70f77990a63c500ed9a7b863`; KFF SHA-256: `1aa52c3e992d8ee4d1b9e9bdb0c62bf7ad03845195136d63f312ade6f30809de`. No dependency was upgraded.

### Actual software mixer result

Reconciliation established that the earlier exact-beta.5 evidence used OpenAL null output and channel/source telemetry, with no saved mixed PCM. This continuation closes that distinct gap using **one newly joined eligible daytime-plains scene**, not a repeated default/UI/battle/portal/rejoin matrix.

The existing bundled OpenAL Soft **1.23.1 Wave File Writer** provided the virtual sink; no audio daemon or replacement audio library was installed. Its actual device query, backend log, native archive hashes and completed WAVE format corroborate the sink. The existing LWJGL 3.3.3 Linux native archive SHA-256 is `9030fed928a71eac2fdf4ce1643cc4ec724d8710e3b437bdce750bdc9e982b2a`; its `libopenal.so` SHA-256 is `524b44b55a27a0176bf5baaf6b860f4aa8c511550b9a6fdab486819feecf3063`. Minecraft's native output limiter remained enabled as recorded in the backend log. The software output is not an OS loopback or physical-speaker recording.

The real client logged in once at client tick **101**. Automatic selection resolved to the approved synthetic local preset, rule `unyielding_089`, `crmp_local:pewter`, in Overworld `minecraft:plains`, time **6000**. One actual ambient source began at tick **138**, owner serial **4**, source **1**. It remained the only active music source through both unmuted output windows. The probe never intercepted decoder PCM, replaced music samples or cancelled music; it muted non-music effects to exclude unrelated assets from this capture. The full production music selection, packaged MP3 decoder and native mixer remained in use.

The evidence contains **one 5.056-second stereo 48 kHz, signed 16-bit PCM segment**, **970796 bytes**, taken from the real final mixer output. It copies one contiguous frame range `[719872, 962560)` unchanged into a standard WAVE header; no sample filtering, resampling, normalization or gain editing occurred. Its SHA-256 is **`f6ed6fb2268db17cf566ac49524db3887461a7c657fd26060f9e2abad8e2e84c`**; PCM payload SHA-256 is `b8b35d51cc9b55b76c25ea0ed49125a180e0354576b475ef255cb91a2e17f39d`. The full startup capture and source MP3/Ogg/ZIP inputs remained disposable and were not uploaded.

Hosted analysis used three original one-second windows, each with 250 ms guards around transitions. Phase-independent sinusoidal fitting identifies the unique intended **374 Hz** CC0 tone. Both stereo channels produced the same measurements:

| Original output window | Intended 374 Hz energy | RMS, relative to full scale | Control result |
|---|---:|---:|---|
| Newly joined ambient | 99.999127% | 0.00709498 | Intended fixture, no clipping |
| Same ambient after native vanilla request | 99.999120% | 0.00709505 | Production cancelled `minecraft:music.game`; inactive, suppression count +1 |
| Native Minecraft master-volume-zero calibration | 0% | 0 | All analyzed samples exactly zero; peak 0 |

In both unmuted windows, fitted energy at the distinct **1100 Hz** vanilla fixture was below **4 × 10^-10** of signal energy; the strongest other approved playlist tone was below **1.8 × 10^-8**. The exact shipped `explore.ogg` fallback and `menu.ogg` references were decoded for comparison only, not played as extra scenarios or uploaded. Across 46 reference windows apiece, their maximum fitted 374 Hz energy was **0.021759%** and **0.015147%**, respectively, clearly distinct from the actual intended output. The reference input/decoded hashes and every analyzed original sample range/hash are in `pcm-analysis.json`.

The frozen raw trace contains **214** sound-executor observations. Monitoring was armed at tick **168**; capture boundaries run from **170** to **272**, with the vanilla request at **205** and master mute at **238**. It records **0 overlaps, 0 wrong/stale music sources and 0 non-music sources** in the capture scope. The native mute barrier and final sound-executor barrier both observed listener gain 0 and no active source. The global start-attempt counter also includes pre-join menu and muted attempts; it is not the count of actual ambient channels. The trace records exactly one real `pewter` source and one MP3 playback stream, with **0 MP3 failures**. No menu, battle, portal or rejoin success is inferred from this short output check.

### Original evidence and retention

One named artifact, [**crmp-evidence-47018236449-1**](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/47018236449/artifacts/15678635103), is **18228174 bytes**, SHA-256 **`172387a111fabf2dfaae2e23ad8f1c40d6a98cb550ac4ced73f32a0c402f5364`**. It contains the unchanged exact JAR, original audit, one bounded mixed WAV, raw observations, hosted waveform analysis, logs and **100 original PNGs: 1 new and 99 retained byte-for-byte**. The index reports `runtime_success=true`, `captured_pcm_verified=true`, `upload_scope_safe=true`, no problems and **715** checked evidence files. The only separate audio payload is the explicitly requested CC0 mixed-output segment. Dependencies, source audio/packs, worlds, player files and private recordings are excluded.

| Original evidence under `build/ci/pcm-output/` | Scope | SHA-256 |
|---|---|---|
| `mixed-output.wav` | Actual bounded mixed PCM; **no screenshot** | `f6ed6fb2268db17cf566ac49524db3887461a7c657fd26060f9e2abad8e2e84c` |
| `pcm-analysis.json` | Hosted waveform identity/control comparisons; **no screenshot** | `6bce509e55d3557a7e927c00160898496b5af028bd37fc13806fffb55d1e8cb2` |
| `client/sound-observations.json` | Actual channels, native controls and file-write boundaries; **no screenshot** | `6be83d4ebf70cc1538b93f54e5520e63fc3d59e537c12b9cb01186f0e4f6e30d` |
| `client/screenshots/ambient-output.png` | Original newly joined scene, 1280×720, tick 169, after three completed render frames | `84f536b67ff797705eef4f17c056d1f9e1b37f7cf25df96cfcb5df8cf524a15a` |
| `client/ambient-output.json` | Paired exact-JAR/run/world/source context | `fa42ae281f36c8b7cc34e995760ed341861c99b29d6a935bdbc0402bbe186868` |

The new PNG was inspected unchanged. It shows the disposable stone platform, colored pillars, gold boundary and the native local-preset status message. The original offline-chat and social-interaction toasts remain visible; it was not cropped, retouched or rerun. The screenshot establishes the rendered scene, not sound. Waveform, source and dedicated-server checks have **no screenshot**. Short dedicated-fixture timing was 1123 ticks, mean 1.344540 ms, p95 2.837539 ms, maximum 180.216982 ms; this is not full-pack performance coverage.

### Preserved initial observer diagnostic and limits

Initial run [47017390550](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/47017390550), observer `fa72e4412606aea691182f53d765c18d2abbbf68`, stopped at the title screen before joining or capturing eligible ambient. The probe queried `ALC_DEVICE_SPECIFIER`, which returned the generic `OpenAL Soft` driver name even though the backend log confirmed `Wave File Writer` opened. The continuation corrected only the observer to query supported `ALC_ENUMERATE_ALL_EXT` / `ALC_ALL_DEVICES_SPECIFIER`, corroborated by the log, and corrected the HRTF configuration's boolean spelling. The [OpenAL maintainer's explanation](https://openal.org/pipermail/openal/2016-September/000535.html) documents the driver/output distinction. This was a probe-startup error, not a demonstrated beta.5 defect.

Initial artifact [15677682517](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/47017390550/artifacts/15677682517), `crmp-evidence-47017390550-1`, is 17829016 bytes, SHA-256 `66b1074eebe6ed02804f8bbecf8d0b404da16cab85223c0e97289940549ed31f`. Its original 1280×720 title-screen failure frame at tick 55, SHA-256 `22fc8bbae8bdb7ea50c7626907c9522bb6b1db2cdfbc2912dd5f282355428388`, and all logs remain retained with their actual failed-run scope. No ambient PCM from that first attempt is claimed.

This result proves the approved synthetic fixture's **actual software mixer output**, beyond the earlier telemetry. It does **not** establish Anya's private soundtrack, full Unyielding/FancyMenu parity, physical-device output or subjective listening. Only approved original CC0 fixture tones were used. All compilation, fixture generation, Minecraft execution and waveform analysis ran on the standard free hosted workflow. Previous wild/default/config/rejoin evidence and historical portal/trainer/PvP scopes remain retained without repeated matrices. No product change, local/TEST/live run, user-environment installation, paid runner, merge or release occurred.

## Exact beta.5 native wild encounter — passed

Run [47007418623](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/47007418623), attempt 1, completed successfully on the standard free GitHub-hosted `ubuntu-24.04` runner. The executed observer commit was `d72c15c0090fe1f8f052e3652cb7582b52acdc0e` (tree `bda8a56537bd671ffa258a76f1b80c38c9fd00e6`). This section is a later documentation-only record, not a new product build or additional executed test.

The exact reused candidate is **`cobblemon-reactive-music-presets-0.1.0-beta.5.jar`**, **951207 bytes**, SHA-256 **`8563feffb12b99e8fd503e1c241afe7e00781777074b63eacbfdecfefdef2291`**, product/build commit **`350c83ff9ea3bbd3caf153997db3941fbf85f352`**. The loaded client runtime and decoder were observed inside that packaged JAR and its jarJar payload; no production development classes or external decoder were on the runtime classpath. Only the separate probe was compiled. Minecraft `1.21.1`, NeoForge `21.1.249`, Java `21.0.13.1+2-LTS`, Cobblemon `1.8.4+1.21.1` and Kotlin for Forge `5.13.0` were recorded. The original approved dependency binaries were checked against live official version metadata and exact sizes/digests; no dependency was upgraded.

### Actual native encounter and channel result

The real client began in daytime plains with the synthetic local-preset `crmp_local:pewter` voice playing. One registered **R press/release** at ticks **156/158** challenged the real wild Magikarp. The client used native **Fight** at tick **302**, then **Thunderbolt** at **313**. The dedicated server's real BattleRegistry recorded the same battle UUID `7e1b85f0-fefb-4e26-b4e3-b98b8a490e59` beginning at server tick **919** and ending at **1211** with **VICTORY**, `isPvW=true`, `fled=false`, `forfeited=false`, and removal from the registry. The probe neither created a battle through a battle API nor set its result.

The source/channel trace records exactly **one** configured native `cobblemon:battle.pvw.default` source at client tick **164**, owner serial **5**, source ID **2**, resolving to the approved `crmp_ci:battle_loop` CC0 stream. The fixture changed to nighttime beach while that same battle remained active. The client battle cleared at tick **452**; its fading channel last played at **510**. Exactly **one** current ambient source, **`crmp_local:plains_night`**, began at **512**, owner serial **6**, source ID **1**. The previous daytime slot was not replayed. Final observation at **624** covered **112 client ticks** after that one return, before the eight-second ambient fixture's natural end.

Independent review of the frozen raw trace found **566 channel samples**, including **38** baseline ambient samples, **348** battle-playing samples and **114** current return-playing samples. There were **0** positive-gain overlaps, **0** duplicate playing channels including zero-gain channels, **0** stale active/paused owners, and **0** vanilla channels after CRMP took ownership. Three vanilla negative controls remained inactive: CRMP cancelled the two outside battle, while Cobblemon's native music filter suppressed the battle-phase control before the NeoForge event. Menu sources were included in exclusivity monitoring, but the existing title-menu scenario was not rerun. Final diagnostics remained `selectedPreset=auto`, `resolvedPreset=unyielding`, `sound=crmp_local:plains_night`, with **0 MP3 failures** and **2305872 decoded PCM bytes**. These preset/alias names refer to the approved synthetic fixture data; no actual private recording was used.

This is **actual source identity and OpenAL state/gain telemetry with null output**, not human listening or physical audible proof. Server timing covered only this short disposable fixture: **1402 ticks**, mean **1.641427 ms**, p95 **3.732157 ms**, maximum **136.69094 ms**; it is not a full-pack or long-session performance claim.

### Original evidence

One artifact, [**crmp-evidence-47007418623-1**](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/47007418623/artifacts/15673572608), contains the unchanged exact JAR, original audit, raw source/channel and server records, independent review, logs, and **98 original PNGs**: **5 new**, **93 retained byte-for-byte**. The ZIP is **16497198 bytes**, SHA-256 **`cb3247fa2404f4ac8bdff77d2040a882ac368799c8af0d2526cd46c4ab5062f6`**. The hosted index reports `runtime_success=true`, `upload_scope_safe=true`, no problems, and **666** checked evidence files. Generated audio, fixture packs, dependency binaries, worlds and player data are excluded. No private soundtrack was copied, hosted or published.

The five new captures are original **854×480**, GUI scale **2** framebuffers after **three completed render frames**. They were visually reviewed unchanged. The native offline-chat warning and startup toasts remain visible in some early captures; the wild target and battle action controls are visible. They were not cropped, retouched or rerun to remove native overlays.

| Scenario | Client tick | Original path under `build/ci/wild-beta5/client/screenshots/` | PNG SHA-256 |
|---|---:|---|---|
| Daytime ambient and wild target before native R input | 155 | `battle-pre-ambient.png` | `16ee0cf0c8c3111b22e7889287a0d29b4e3f4ffc1ed5176bcad7e12c2f2b25aa` |
| Actual native wild battle, Fight/Catch/Run controls | 234 | `battle-active.png` | `1afe7b4af084b69adc8d7f9fe9cecf47e89ea9af78a2939801a126a479b0dcb0` |
| Same battle after nighttime beach context change | 301 | `battle-priority.png` | `b1e926c3bf06644d4f59da671d07ba1da3ea5debe22cb6c52f24617df2c2d502` |
| Native move-selection screen before Thunderbolt | 312 | `battle-move-ui.png` | `f749e3583080c58e09261b34d845510a3f2186428b7af5e1cff501beec95ff06` |
| Gameplay after native victory and current ambient return | 613 | `battle-ambient-return.png` | `e1b5a1336df7a62a3889595d33a1e0465d6a80ff13ec8d3bf366981d63c4b20e` |

Each PNG has a paired JSON with the same run, observer commit, product/JAR identity, actual native battle state and context. The raw `build/ci/wild-beta5/client/sound-observations.json` is **600006 bytes**, SHA-256 `5dfe4728b874beb1bdd839d84171e1df29f0e342745c0621e191dc5444c034f8`; independent review is `build/ci/wild-beta5/independent-review.json`, SHA-256 `9506c14c08d7d9d2a142ba15fde5afa7cddc214a27b797d559153be37db28450`. **No screenshot** proves these audio claims or the dedicated-server registry result; those rely on the raw records. Screenshots establish the actual rendered scenario and native controls.

The exact-beta.5 default/config/rejoin evidence and historical beta.4 portal and beta.3 trainer/wild-flee/PvP evidence are retained with their original run/candidate scope. No active or previously passing case was rerun. This closes the missing exact-beta.5 native wild-victory check only. Private soundtrack listening, the full Unyielding/FancyMenu stack, beta.5 trainer/PvP/flee sweeps and long-session or physical-audio-device coverage remain outside this result.

## Exact beta.5: one normal Disconnect and same-server rejoin

**Completed result:** [run 46994567085, attempt 1](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46994567085) passed on observer/input harness commit `55bf825f4df43bc6020e88fa62288f7c29934ca2`. The product remains the unchanged beta.5 from `350c83ff9ea3bbd3caf153997db3941fbf85f352`, 951,207 bytes, SHA-256 `8563feffb12b99e8fd503e1c241afe7e00781777074b63eacbfdecfefdef2291`. Both the dedicated server and rendered client loaded that packaged JAR. The retained artifact's JAR is byte-for-byte equal to the previously delivered beta.5. Only observer/input and documentation changes were made.

| Observed event | Original client tick / result |
|---|---|
| Native Escape and Disconnect | Escape 262; one Disconnect click 272 |
| Actual old-world voice release | At the sound-executor logout barrier, tick 272, owner 4 / source 3 is `stopped`; no playing, paused or zero-gain music remains |
| World gone | Tick 273; 77 disconnected channel observations with no old-world voice |
| Native same-server rejoin | Direct Connection, typed `127.0.0.1:25565`, one Join Server click 352; second real login 372 |
| First actual resumed source | `crmp_local:pewter`, new owner 9 / source 1, tick 401: 29 client ticks after login |
| Exactly-once observation | One resumed source; 101 client ticks through completion 502, with 102 actual gameplay playing samples before the eight-second tone naturally ends |
| Playback conflicts | 446 source/channel observations; zero overlap, duplicate playing channels (including zero-gain channels), stale owners, wrong sources or vanilla after ownership |
| Final state | Automatic selection resolves to the synthetic local preset; daytime `minecraft:plains`, Overworld, time 6000; one actual source playing at gain 1.0 |

The dedicated server independently recorded login → logout → login for the disposable player on one unchanged server process, with the same biome/dimension/time at all three events. Client records confirm a new connection and client-world object. The 32 synthetic MP3 validations had no failures; decoded playback increased from 1,423,872 bytes before disconnect to 2,847,744 at completion. The actual runtime was Minecraft 1.21.1, NeoForge 21.1.249, Java `21.0.13.1+2-LTS`, Cobblemon `1.8.4+1.21.1` (`xsVHrAsY`) and KFF `5.13.0` (`9ZlVvei8`), with approved dependency sizes/hashes checked against live official metadata. Short dedicated-fixture timing was 1,300 ticks, mean 1.8134 ms, p95 4.7580 ms, maximum 261.8464 ms; this is not full-pack performance evidence.

[Artifact `crmp-evidence-46994567085-1`](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46994567085/artifacts/15667327097) is 15,990,455 bytes, SHA-256 `c7b5743158dcf744d808b12d7b4d65b052ccfc02617f1b80c4b4727a1b2d5dda`. It contains five new original PNGs, all 87 prior originals, the original startup-diagnostic frame, exact JAR, raw source/channel trace, independent review, native input records, server connection events, dependency hashes and logs: 93 original PNG files total. Its index reports `runtime_success=true`, `upload_scope_safe=true`, and no problems. No generated fixture audio/ZIP, separate dependency JARs, world/player files or private recordings are included; the audited product JAR retains its shipped licensed examples and decoder. The raw audio record is `build/ci/rejoin/client/sound-observations.json`, SHA-256 `95243ed58e6c567cb0f9c288001c74620a2b8a326241e0c0a1eac0a81668e3b6`; the independent review is `build/ci/rejoin/independent-review.json`. These audio/server assertions have **no screenshot**.

All five new original framebuffers were inspected unchanged at 1280×720, GUI scale 2, after three completed render frames. Under `build/ci/rejoin/client/screenshots/`:

| Original PNG | Actual visual scope | SHA-256 |
|---|---|---|
| `before-disconnect.png` | Daytime fixture world before Escape, tick 261 | `552f01a36e3dc1b7f45f982920302aa3a7819016039df8c5661d6dd8dd345f90` |
| `disconnect-control.png` | Native Pause menu with Disconnect, tick 271 | `f0c90cca66c076cca32b139e68b51a44207f400b65b1dd87a68e18c08477e4b5` |
| `disconnected.png` | Multiplayer screen after leaving the world, tick 337 | `224e0ec1a3199ac73e6c45de22187c2e36eabae3e6f182137fea641f0b36d159` |
| `rejoin-control.png` | Native Direct Connection form with the typed loopback endpoint, tick 351 | `520d60f48fed30a09d67ee57632ddfa06b03d5ec46fee37b42d67d1afd7adc0a` |
| `after-rejoin.png` | Gameplay in the same fixture biome after rejoin, tick 501 | `98ebf8d847e51c58d3e1b1e4b48c3dcd39a46a039acf17009c058bac59bedbcf` |

The disconnected frame includes an unselected LAN-discovery advertisement. Its automatic scenario caption says “empty”; the actual original is preserved and this table states its observed scope. The input trace shows rejoin through Direct Connection to the typed loopback endpoint, not through that row. The visible Pause-menu blur is Minecraft's native screen; this check neither changes nor repeats the already-passing mod-owned configuration UI audit. Screenshots establish visual context, not audible output.

**Initial observer diagnostic:** [run 46993537887](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46993537887), harness `10c87b50cdfc3cb30d00dcad6e8c2236166e2479`, compiled successfully and verified the exact client/server JAR and approved dependency hashes, then stopped before any login. `ConnectScreen.startConnecting` calls Minecraft's disconnect cleanup even with no player, world or connection. The observer incorrectly treated that empty cleanup as a live-session exit. The original title-screen failure capture and 13 audio samples are retained with their actual failed scope; no disconnect/rejoin product result is claimed from that attempt. The observer now records verified empty-session cleanup separately while still requiring exactly two real logins and one real logout, checked independently against the dedicated server. The corrected continuation retains all 88 originals from artifact `15667026128`, including the original 87 completed-evidence captures, without changing beta.5 or repeating a passed matrix.

**Executed fixture scope:** No new product build or gameplay change. The `[rejoin]` route reuses beta.5 from product commit `350c83ff9ea3bbd3caf153997db3941fbf85f352`, 951,207 bytes, SHA-256 `8563feffb12b99e8fd503e1c241afe7e00781777074b63eacbfdecfefdef2291`. It retains all 87 original PNGs and raw results from successful run `46951028324` (artifact `15645086533`), including the already-proven default/UI switch and historical portal/trainer/wild/PvP evidence. Those exercises are not repeated.

Only the separate input/observer fixture is compiled on standard free `ubuntu-24.04` Actions. Production source, runtime dependency pins, synthetic fixture generator and packaged JAR are gated unchanged. Minecraft 1.21.1, NeoForge 21.1.249, Java 21, Cobblemon 1.8.4+1.21.1 (`xsVHrAsY`) and KFF 5.13.0 (`9ZlVvei8`) retain their approved exact sizes/hashes and live official metadata checks.

The native path is Escape → Disconnect → Direct Connection → `127.0.0.1:25565` → Join Server, within one client process and one unchanged dedicated server. Read-only client/server connection events must confirm one logout and two logins. Actual sound requests, uniquely identified source owners, and OpenAL state/gain on the sound executor must show the old daytime-plains `crmp_local:pewter` voice stopped at the logout barrier, no old paused/playing voice while disconnected, and exactly one fresh intended source after rejoin in the same biome/time. The resumed source is observed for at least 100 client ticks (at least 80 actual gameplay playing samples), before the eight-second fixture naturally ends. Duplicate/overlapping, stale, fallback and vanilla music fail the check; independent menu music is allowed outside the world. No observer changes production music state.

Five new unchanged framebuffer captures were recorded: before disconnect, native Disconnect control, disconnected multiplayer screen, native same-server Direct Connection form, and resumed gameplay. Each waits for three completed rendered frames and records the exact product, observer commit, run and PNG hash. Audio, server and timing assertions have **no screenshot**; the raw trace and independent review establish those claims. One named `crmp-evidence-<run>-<attempt>` artifact consolidates exact JAR, all originals, logs and results, while excluding generated audio/fixture ZIPs, dependency JARs, worlds/player files and credentials.

Only approved original CC0 synthetic short tones are used. This checks one normal reconnect, not forced kicks, network failures, server restarts, reconnect stress, Anya's private recordings, the full Unyielding/FancyMenu stack, physical audio output or human listening. Run 46994567085 satisfied this bounded normal-rejoin check. Later documentation-only commits are unbuilt and do not replace its tested product or executed observer commit.


All compilation and test execution are restricted to the repository's free, standard GitHub-hosted Ubuntu runner, using Minecraft 1.21.1, NeoForge 21.1.249 and Java 21. The runtime scripts refuse a local invocation. No existing player instance, server, or world is used.

The checks below are configured verification gates. Completed and pending coverage must be distinguished using the specific run and result. Use the commit, run, exact JAR checksum and successful steps in the resulting artifact to establish coverage. A failed run may upload partial diagnostic evidence.

## Fresh-config default on exact beta.5: existing evidence reconciled

**Covered by reused exact-candidate evidence:** the initial portion of [successful run 46951028324, attempt 1](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46951028324) already exercises this fresh-config default before its later native preset switch. This reconciliation reads the original source/channel trace and fixture setup; it does not launch a new run or claim a new capture. Product commit remains `350c83ff9ea3bbd3caf153997db3941fbf85f352`; the executed observer/input harness is `50a950e2e7c8d286d8892017e20dd374a4aaa06a`. The exact beta.5 JAR is 951,207 bytes, SHA-256 `8563feffb12b99e8fd503e1c241afe7e00781777074b63eacbfdecfefdef2291`.

The executed [driver](https://github.com/WeepingAngeIs/zC-R-M/blob/50a950e2e7c8d286d8892017e20dd374a4aaa06a/scripts/ui_playback.py) refuses an existing client or server game directory. Its [fixture setup](https://github.com/WeepingAngeIs/zC-R-M/blob/50a950e2e7c8d286d8892017e20dd374a4aaa06a/scripts/battle_smoke.py) seeds the approved Cobblemon configuration and Minecraft options and copies the exact mod files and synthetic local ZIP; it seeds no CRMP user configuration or preset selection. That establishes a fresh CRMP configuration through the executed setup. The local ZIP contains 32 original CC0 test tones; its recorded hash matches the pack actually imported by the client. The unchanged audited JAR contains the shipped CC0 Standalone fallback as well. Its later successful native selection is an actual positive control that the fallback was available and playable.

Before any UI input, `connected.json` and `normal-world.json` report `selectedPreset=auto`, `resolvedPreset=unyielding`, `sound=crmp_local:pewter`, and actual playback in daytime Overworld plains. The first record already has 32 MP3 validation passes and 705,600 decoded playback PCM bytes. The first native UI input is Escape at tick 457; the first deliberate preset choice is the Standalone click at tick 490. The original audio trace establishes the default independently of the status text:

| Original observation | Result |
|---|---|
| First actual ambient source | `crmp_local:pewter`, streaming source at client tick 139 |
| World channel observations before the first UI input | 322 |
| Actual local-preset playing observations before the first UI input | 318 |
| Audible world sound IDs in that interval | Only `crmp_local:pewter` |
| Overlapping music / vanilla world-channel observations in that interval | 0 / 0 |
| Standalone `crmp:explore` starts before the deliberate preset choice | 0 |
| Fallback positive control after the explicit click | `crmp:explore` starts at tick 494 |

The first actual local channel is `AL_PLAYING` with nonzero gain on Minecraft's sound engine. Initial `crmp:menu` source events belong to the separate title/loading context and are not world fallback selection. The complete 693-sample trace also reports zero music overlap and zero vanilla-after-ownership observations. This is authoritative channel evidence with the OpenAL null driver, not human listening.

The unchanged [artifact `crmp-evidence-46951028324-1`](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46951028324/artifacts/15645086533) is 12,826,750 bytes, SHA-256 `81ca55ad80378bf837e621e718d7063698bfe6eb129ce84642ce310c7b740f7c`. The primary raw record is `build/ci/ui-playback/client/sound-observations.json`, SHA-256 `625b5ff07cbfef8f67d61e4a78cf27428f184a190a3c1f09089068db52b6a1fb`. Configuration freshness and channel assertions have **no screenshot**. Reuse the original `normal-world.png` (tick 456, before any UI input) and `normal-settings.png` (tick 489, before any preset selection) from `build/ci/ui-playback/client/screenshots/` for their actual visual context only; their paired JSON retains the original run, product, harness and image hashes. All 87 original capture files remain unchanged.

The approved runtime was Minecraft 1.21.1, NeoForge 21.1.249, Java `21.0.13.1+2-LTS`, Cobblemon `1.8.4+1.21.1` and KFF `5.13.0`. The `unyielding` identifier and `pewter` alias describe the fixture's existing mapping metadata, not private recordings. This result establishes the supplied CC0 fixture's automatic default with the fallback present; it does not claim Unyielding soundtrack parity, full-pack parity, human listening or physical audio verification. No music bytes, new artifact, test run or product change were created for this reconciliation. Later documentation-only commits remain unbuilt and do not replace the original tested candidate.

## One native UI choice during playback on exact beta.5

**Completed result:** [run 46951028324, attempt 1](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46951028324) passed on observer/input harness commit `50a950e2e7c8d286d8892017e20dd374a4aaa06a`. The tested product remains the unchanged beta.5 from commit `350c83ff9ea3bbd3caf153997db3941fbf85f352`, 951,207 bytes, SHA-256 `8563feffb12b99e8fd503e1c241afe7e00781777074b63eacbfdecfefdef2291`. The single run used the existing standard free `ubuntu-24.04` workflow after confirming the branch was idle. No trigger retry or production rebuild occurred.

Native Escape / Mods / typed search / CRMP row / Config reached the existing screen. The one Standalone fallback click occurred at client tick 490; the first actual chosen `crmp:explore` source started at tick 494, four client ticks later. Done at tick 519 and Escape through both parent screens returned to gameplay at tick 527. The observation window then covered 201 further gameplay ticks with 201 actual selected-channel playing observations. The final state remained Standalone, daytime Overworld plains, `crmp:explore`, active playback, with the actual OpenAL channel at gain 0.65.

| Independently reviewed native channel evidence | Result |
|---|---:|
| All channel samples | 693 |
| Armed pre-choice `crmp_local:pewter` playing samples | 72 |
| Chosen `crmp:explore` playing samples, including the UI | 256 |
| Chosen playing samples in the gameplay observation window | 201 |
| Doubled music / stale playing samples / wrong source events | 0 / 0 / 0 |
| Old-track requests / vanilla after ownership / menu restarts | 0 / 0 / 0 |

[Artifact `crmp-evidence-46951028324-1`](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46951028324/artifacts/15645086533) is 12,826,750 bytes, SHA-256 `81ca55ad80378bf837e621e718d7063698bfe6eb129ce84642ce310c7b740f7c`. It contains four new original captures and all 83 retained originals, the exact unchanged JAR, raw source/channel observations, an independent review, native inputs, dependency hashes, logs and results. The index reports `runtime_success=true`, `upload_scope_safe=true` and no problems. The dedicated server and rendered client both verified the exact JAR, Minecraft 1.21.1, NeoForge 21.1.249, Java `21.0.13.1+2-LTS`, Cobblemon `1.8.4+1.21.1` (`xsVHrAsY`) and KFF `5.13.0` (`9ZlVvei8`). The approved dependency sizes/hashes were checked against live official metadata.

**Original visual review:** all four 1280-by-720 / GUI scale 2 PNGs under `build/ci/ui-playback/client/screenshots/` were inspected without modification. `normal-world.png` shows the unobstructed daytime fixture, `normal-settings.png` shows Automatic/local Unyielding before the click, `normal-selected.png` shows readable Standalone selected/playing status and the focused native button, and `playback-return.png` shows gameplay after closing the UI. The world remains visible around the compact panel. The before/after world PNGs have identical bytes in this static camera view; separate original records identify their actual capture times and phases. The raw channel evidence establishes the audio change. No image is presented as proof of sound, and no passing case was rerun merely to replace its images.

The completed beta.5 UI matrix recorded `crmp_local:pewter` before selection and `crmp:explore` while Standalone was selected. It restored Automatic before returning to gameplay and did not record actual OpenAL channels, so it does not establish exclusive chosen playback after closing the screen. No equivalent pass is claimed from those earlier captures.

An explicit `[ui-playback]` continuation reuses the exact 951,207-byte beta.5 JAR from run 46940998025, product commit `350c83ff9ea3bbd3caf153997db3941fbf85f352`, SHA-256 `8563feffb12b99e8fd503e1c241afe7e00781777074b63eacbfdecfefdef2291`. The hosted source gate rejects production, rule metadata or dependency changes; the JAR is never rebuilt. It retains all 83 previous original captures and their actual binary/run scopes. Only the separate input/observer probe is compiled on the existing free `ubuntu-24.04` workflow, using the approved Minecraft 1.21.1, NeoForge 21.1.249, Java 21, Cobblemon 1.8.4+1.21.1 and KFF 5.13.0 inputs.

The single new case starts with ordinary daytime plains music, reaches CRMP configuration through native Escape / Mods / search / Config, clicks the existing Standalone fallback control once, then returns with Done and Escape. It must observe an actual `crmp_local:pewter` channel before the click and `crmp:explore` afterward, including at least 200 client ticks and 120 actual playing-channel observations back in gameplay. The first newly started source after the click must be the chosen source within 100 client ticks. An independent review of the raw source events and OpenAL states/gains rejects doubled music, old-track requests/restarts, stale playback after the handoff, vanilla-after-ownership and menu restarts. This is one native user choice at 1280-by-720 / GUI scale 2, not a repeat of the normal/compact UI or portal matrices.

Four original completed-frame captures show biome playback context, configuration before selection, selected status, and gameplay afterward. Pictures show UI/world context only; actual playback and no-overlap claims require `ui-playback/client/sound-observations.json` and `ui-playback/independent-review.json`, which have **no screenshot**. Original CC0 short fixtures and the existing shipped CC0 fallback are the only audio. The mapping metadata is separate from Anya's private recordings, which were not copied, played or uploaded. Run 46951028324 satisfied this targeted check. OpenAL null output is not human listening or physical audio verification. The full Unyielding/FancyMenu stack and disconnect/rejoin remain outside this check. Portal, battle and normal/compact UI passes retain their prior exact binary/run scopes. Later documentation-only commits are unbuilt and do not replace either the tested product or this successful harness run.

## In-world configuration visibility

**Completed result:** [run 46940998025, attempt 1](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46940998025) passed on product and harness commit `350c83ff9ea3bbd3caf153997db3941fbf85f352`, using the existing standard free `ubuntu-24.04` runner. The exact packaged candidate is `cobblemon-reactive-music-presets-0.1.0-beta.5.jar`, 951,207 bytes, SHA-256 `8563feffb12b99e8fd503e1c241afe7e00781777074b63eacbfdecfefdef2291`. The disposable dedicated server and actual rendered client both loaded this audited JAR; production development classes and an external decoder were excluded from the runtime classpaths.

The audit finds one mod-owned configuration screen, `PresetScreen`, registered through NeoForge's `IConfigScreenFactory`. No additional UI was introduced. The original `playlist/cold-preset-screen.png` and `cold-explicit-local.png` from run 46736208923 were inspected and show its full-screen blur during in-world configuration. Those original beta.2 captures remain unchanged in the consolidated history, with their actual product and run scope.

Beta.5 replaces only the in-world backdrop with a centered 320-by-224 logical-pixel translucent panel, bounded to the available width. The live world around it is neither blurred nor dimmed by CRMP. The six existing controls and their player-side callbacks remain unchanged; status text has bounded backing, and local-pack detail wraps to two lines with its complete hover tooltip. Out-of-world rendering remains on the existing path. The hosted source gate and exact JAR comparison confirm that `ClientRuntime.class` and `TransitionGate.class`, including the verified beta.4 portal handoff fix, are byte-for-byte identical to beta.4 from run 46934607152.

The user-facing path passed through native Escape, Mods, typed search, the CRMP row, and Config through the registered production factory. The probe dispatched native screen mouse press/release and keyboard events, never a direct preset setter, factory call or button callback. A real native window resize established the compact case.

| Rendered case | Logical GUI, scale 2 | Native controls and readability | World ticks while open |
|---|---|---|---:|
| Normal, 1280 by 720 | 640 by 360 | All six controls and labels fit; mouse and keyboard selection, tooltip and return passed | 101 |
| Compact, 854 by 480 | 427 by 240 | All six controls and labels fit; mouse and keyboard selection, tooltip and return passed | 103 |

At both sizes, a mouse click selected Standalone, Tab reached all six controls, and Enter selected Standalone. The native Tab cycle was Unyielding, Standalone, Custom JSON, Server preset, Done, Automatic. Local Unyielding was restored by mouse, its tooltip rendered, and Automatic was restored before Done and Escape returned through the parent screens to the world. The final state was `selectedPreset=auto`, `resolvedPreset=unyielding`, `screen=in_world`, `voicePlaying=true` and `mp3Failures=0`. Custom JSON and Server preset were reached by keyboard but their behavior was not re-exercised by this UI-only check.

**Original visual review:** all eight new, unaltered PNGs were inspected. Each size has `world`, `settings`, `selected` and `tooltip` captures under `build/ci/ui/client/screenshots/`. The magenta/cyan world markers and terrain remain sharp outside the panel. Button labels, selected/playing status and wrapped detail are readable; native tooltips fit the viewport. Ordinary fixture chat remains visible behind and beside the panel, especially at compact size, and was not removed or retouched. Each capture waited for three completed render frames. The paired static side strips outside the panel had zero mean RGB difference from their same-size world frames: 39,991 sampled pixels at normal size and 7,137 at compact size. This comparison establishes the bounded fixture's unchanged outside-panel pixels, not visibility at every possible window size or in another mod's UI.

[Artifact `crmp-evidence-46940998025-1`](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46940998025/artifacts/15639338057) is 12,119,566 bytes, SHA-256 `2da4c7c0e3d10fe0585fbc8a5c29a39ca14349a0d12f15e7132d4df1027c2f6b`. It consolidates the exact JAR, eight new originals and all 75 retained originals, paired scenario/provenance JSON, native input records, logs and results. The evidence index reports `runtime_success=true`, `upload_scope_safe=true` and no problems. Candidate identity, unchanged playback bytecode, dependency hashes and retained-file verification have **no screenshot** and use their JSON/log evidence.

The runtime was Minecraft 1.21.1, NeoForge 21.1.249, Java `21.0.13.1+2-LTS`, Cobblemon `1.8.4+1.21.1` (`xsVHrAsY`) and Kotlin for Forge `5.13.0` (`9ZlVvei8`). The exact approved dependency sizes and hashes were checked against live official metadata on the hosted runner. All fixture audio was original CC0; the screen's local Unyielding label refers to the preserved data mappings with synthetic recordings. No private songpack or recording was used, heard or uploaded.

This continuation ran only after the previous portal work finished and did not repeat passing battle, portal, unit, default or reload cases. Portal evidence remains beta.4; trainer/wild/PvP and other retained checks keep their original binary and run scope. The command entry `/crmpclient preset`, out-of-world configuration, vanilla/other mods' screens, the complete Unyielding/FancyMenu stack, disconnect/rejoin, human listening and physical audio output were not verified in this run. Later documentation-only commits are unbuilt and do not replace the tested candidate above. No TEST/live/PC installation, merge or release was performed.

## Native dimension handoff continuation

### Confirmed dimension regression and verified beta.4 portal handoff

**Completed result:** [run 46934607152, attempt 1](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46934607152) passed on product and harness commit `d1c0351f7496a89d3f86e2fc052beda6ad8f7bd0`, on the existing standard free `ubuntu-24.04` runner. The exact packaged candidate is `cobblemon-reactive-music-presets-0.1.0-beta.4.jar`, 950,367 bytes, SHA-256 `daed8454569b8c1ddb3c43d433ff7e7a712ca6e37315e43d68377b3d651496ee`. Both the dedicated server and real client loaded that audited JAR; production development classes and an external decoder were excluded from the client runtime. [Artifact `crmp-evidence-46934607152-1`](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46934607152/artifacts/15636592562) is 10,983,706 bytes, SHA-256 `1716a777407a7a8a2ab7cac93a1e7ccb2ebff713686556a445ec07c741344187`, and consolidates five new original PNGs with all 70 prior originals, the exact JAR, raw observations, logs and independent review.

The non-operator Survival player walked through ordinary portals in both directions using registered movement input and the normal portal cooldown. Both authoritative server event stacks include `Entity.handlePortal`; neither crossing used administrative teleportation. While the player was in the Nether, the fixture changed the Overworld from daytime plains to nighttime beach. The first newly started source in each context was correct:

| Current context | First source | Client ticks after context arrived | Actual current-pool playing observations |
|---|---|---:|---:|
| Daytime Overworld plains | `crmp_local:pewter` | 26 | 152 |
| Nether wastes | `crmp_local:nether` | 9 | 441 |
| Returned Overworld, nighttime beach | `crmp_local:plains_night` | 3 | 105 |

Across 773 actual audio-channel observations, the trace and independent review found **zero** overlapping music samples, wrong ambient source events, late outgoing samples, vanilla playback after ownership, or menu restarts after joining. All three native vanilla-music negative controls were cancelled and inactive. Each context checkpoint had 1,058,400 newly decoded MP3 PCM bytes; the final client recorded 7,119,360 playback PCM bytes and zero MP3 failures. The short dedicated fixture recorded 1,451 ticks, mean 1.77 ms, p95 4.52 ms and maximum 145.37 ms; these are not full-pack load guarantees. `evidence-index.json` reports `runtime_success=true`, `upload_scope_safe=true` and no problems.

The actual runtime was Minecraft 1.21.1, NeoForge 21.1.249, Java `21.0.13.1+2-LTS`, Cobblemon `1.8.4+1.21.1` (`xsVHrAsY`) and Kotlin for Forge `5.13.0` (`9ZlVvei8`). Exact approved official dependency sizes and hashes were rechecked in the hosted run. Audio consists only of original CC0 fixtures using the preserved mapping metadata; no private songpack or recording was copied, decoded, heard or exported.

**Original visual review:** all five new 854-by-480 PNGs were inspected without alteration. `overworld-before.png` shows the lit portal in daylight, `outbound-portal.png` shows actual portal immersion, `nether-active.png` shows the Nether portal/terrain and native Nether advancement, `return-portal.png` shows portal immersion from the Nether, and `overworld-return.png` shows the portal in the nighttime Overworld. Ordinary offline-server notifications remain in the first three frames. Every checkpoint waited for three completed render frames. The original files are under `build/ci/handoff/client/screenshots/`, paired with scenario, exact JAR identity, run, source and PNG hashes. Pictures establish visual context only; source/channel, decoder, native-event and timing assertions have **no screenshot** and are supported by the separate JSON/logs.

Trainer, wild and PvP passes remain explicitly historical **beta.3** evidence from their original runs. Their original captures and the failed beta.3 dimension trace are retained byte-for-byte, with the earlier visual limitations unchanged. No passing battle, unit, default or reload case was repeated, and no beta.4 revalidation of those cases is claimed. Disconnect/rejoin, third-party dimensions, the full Unyielding/FancyMenu stack, physical audio hardware and human listening remain untested. This result documents one native portal round trip on beta.4; later documentation-only commits are unbuilt and do not replace the tested candidate above.

[Run 46934052356](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46934052356), harness `f4661cf574e11c902509c7dd5ef45e8878a7e3c5`, reached a genuine native Overworld-to-Nether portal transition on the exact beta.3 JAR. The dedicated stack includes `Entity.handlePortal`; the client world became Nether at tick 277. Production requested the stale `pewter` track at tick 277 and started it at tick 279. The trace records one wrong ambient source and zero overlaps, vanilla-after-ownership samples or menu restarts. The original three new PNGs and raw trace are retained with their failed scope; the failure framebuffer is the actual `ReceivingLevelScreen`, not a completed Nether view.

The narrowly scoped beta.4 fix discards the old voice, selection and transition gate when the actual `ClientLevel` object changes, even if the preset object is unchanged. It waits for the destination player, loaded biome chunk and the end of `ReceivingLevelScreen` before selecting the current context. Ordinary same-world debounce remains intact. Existing external-music yielding delegates to the same invalidation logic without changing its behavior. The client clears its level reference on disconnect.

An explicit `[dimension-fix]` continuation builds/audits beta.4 only on the free hosted runner, then runs the original native portal case on that exact packaged client/server candidate. It retains all 70 previous original captures and the original setup diagnostic. The five beta.3 focused tests and previous trainer/wild/PvP/default/reload passes remain historical evidence on their original binaries; they are not labelled as beta.4 revalidation and are not repeated. Acceptance requires first sources `pewter`, `nether`, then `plains_night`, fresh PCM in each context, native portal events, no music overlap, no stale restarts, and original completed-frame captures. Run 46934607152 satisfied these requirements on the exact candidate identified above.

The initial [run 46933750622](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46933750622), harness `8710e866883b95e7345d9834d24b6fe5b61d0d82`, compiled the isolated probe and verified exact packaged-server startup. It stopped during world preparation because the driver incorrectly expected `/say` output in the RCON reply. The retained server log contains `CRMP_NATIVE_PORTAL_READY`, proving that normal fire activated the portal. The corrected driver uses the terminal native `execute if block` result. That incomplete run launched no client and has **no new screenshot or dimension pass**; its original diagnostic files are retained in `reused-setup-46933750622` in the continuation artifact.

The earlier explicit `[dimension-handoff]` continuation attempted the previously uncovered vanilla Nether portal round trip during actual playback. It reused the exact beta.3 JAR and all 67 original captures from trainer [run 46867473084](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46867473084), including retained wild/PvP evidence. Production inputs, original screenshots, completed tests and battle results remained unchanged. Only the separate observer/input probe was compiled on the standard free hosted runner. That attempt exposed the genuine stale-track regression above; it did not pass the round trip.

The disposable dedicated server builds and lights two ordinary obsidian portals. A real non-operator Survival client walks into each portal using registered forward input; the vanilla cooldown elapses outside the portal. Only the initial fixture position uses `/tp`; neither dimension crossing uses an administrative teleport, synthetic dimension event, or direct battle/music state write. The server records `PlayerChangedDimensionEvent`, actual dimensions and its native dispatch stack. The client records each real world change and first started ambient source, including actual OpenAL channel states/gains throughout both transitions. The exact native event API and completed-frame capture API were inspected in the official NeoForge 21.1.249 source archive, SHA-256 `59d680299ee7c02f296875dfc772e56d1b3fef952068d0fc76cf1d2916d35d3d`.

The source mapping must select `pewter` in daytime Overworld plains, `nether` in Nether wastes, and `plains_night` after the Overworld is changed to nighttime beach while the player is away. The first new ambient source in each context must be current; no doubled music is allowed. An outgoing voice may finish its configured fade, but it must not remain after the bounded 100-client-tick handoff deadline. Each current pool must produce new MP3 PCM and actual playing-channel observations. Native vanilla-music attempts before, inside and after the Nether must be cancelled. Menu music must not restart during portal travel.

Five original completed-frame checkpoints cover the initial Overworld, outbound portal, current Nether pool, return portal and final nighttime Overworld. The single named `crmp-evidence-<run>-<attempt>` artifact also retains the exact JAR, all prior originals, source/channel traces, authoritative server events/timing, hashes, logs and independent review. Nonvisual assertions have **no screenshot**; images establish context only. All fixture music is original CC0 synthetic tones, including Nether vanilla-music overrides. No private recordings are used or exported. This case does not test disconnect/rejoin, third-party dimensions, the full Unyielding/FancyMenu stack, human listening or physical audio hardware. The completed result above establishes this scope for beta.4 run 46934607152 only.

## Beta.3 battle return regression

### Authorized native NPC binding and trainer-only continuation

**Completed result:** [run 46867473084, attempt 1](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46867473084) passed on harness commit `142d02355cd80d1a96357b9a4128bb3571278a2e`. The candidate remains the unchanged `cobblemon-reactive-music-presets-0.1.0-beta.3.jar`, product commit `60128be9aeade136d8dbe5ab55cb435e77d27312`, 950,191 bytes, SHA-256 `a35dbe21cc479a8783d5bffcbc52b24e850c4623d5948df02dbac782d8905e80`. [Artifact `crmp-evidence-46867473084-1`](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46867473084/artifacts/15596237044) is 9,724,381 bytes, SHA-256 `f33ce3b2d3af2eaee9b66f5bb4e5ab9993fbe7e1ca4c4fb65834293d93cefa1a`. It consolidates five new original PNGs and all 62 retained originals, plus the exact JAR, logs and observations. The prior passing wild/PvP jobs and candidate tests were not rerun.

Normal registered right-click input reached the supported interaction once through `ServerboundInteractPacket`, `ServerGamePacketListenerImpl` and `NPCEntity.mobInteract`. The native registry and client shared battle UUID `e2203026-6251-408c-a938-6594a04afa4e`, with actual `PlayerBattleActor` and `NPCBattleActor`, `isPvN=true`, native `cobblemon:battle.pvn.default` music, and authoritative `FORFEIT`/registry removal after the visible confirmation. The binding contains no exit or sound hook.

| Trainer result | Observed value |
|---|---|
| Actual OpenAL channel observations / battle-playing observations | 468 / 334 |
| First ambient after daytime plains changed to nighttime beach during battle | `crmp_local:plains_night`, client tick 480 |
| Last sampled playing battle channel | Client tick 478 |
| Stale ambient source events / stale ambient samples | 0 / 0 |
| Overlap samples / vanilla samples after CRMP ownership | 0 / 0 |
| Vanilla samples before ownership | 0 |
| Vanilla negative controls during battle and after return | Both remained inactive |
| Dedicated server tick p95 / maximum, across 1,162 ticks | 5.02 ms / 140.52 ms |

These are short disposable-fixture measurements, including startup, not a full-pack load guarantee. Runtime identities are Minecraft 1.21.1, NeoForge 21.1.249, Java `21.0.13.1+2-LTS`, Cobblemon `1.8.4+1.21.1`, and KFF `5.13.0`; exact official dependency hashes and packaged-product isolation passed. `evidence-index.json` reports `runtime_success=true`, `upload_scope_safe=true` and no problems.

**Original visual review:** all five new PNGs were inspected unchanged. `pre-ambient.png` shows the actual trainer NPC in daylight; `active.png` shows native battle controls and the trainer sending out Magikarp; `priority.png` shows the native trainer battle at night; `forfeit-confirmation.png` shows the actual Forfeit confirmation; `ambient-return.png` shows the nighttime world with battle controls removed. The first two retain ordinary offline-server chat/social notification overlays; the later images show the complete trainer/opponent HUD. All five are in `build/ci/battle-cases/trainer-forfeit/primary/screenshots/`, paired with JSON and original hashes. Pictures establish context; the separate source/channel and authoritative server records establish audio and lifecycle assertions. No screenshot or listening claim is made for those nonvisual checks.

The subsequent trainer request explicitly authorizes a supported exact-version NPC binding in the disposable fixture. An explicit `[trainer-battle]` commit reuses the unchanged beta.3 JAR and all 62 original captures from green [run 46850547033](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46850547033). Completed wild victory/flee, PvP, title/default/reload and focused-test exercises are retained, not rerun. The target remains Minecraft 1.21.1, NeoForge 21.1.249, Java 21, Cobblemon 1.8.4+1.21.1 (`xsVHrAsY`) and KFF 5.13.0 (`9ZlVvei8`). The hosted runner rechecks their exact official sizes and hashes.

`src/trainerBinding/java/dev/anya/crmp/probe/TrainerInteraction.java` implements Cobblemon's public `NPCInteractConfiguration` extension point. It registers `crmp_ci:trainer_184` on both sides and invokes the Java overload `BattleBuilder.INSTANCE.pvn(ServerPlayer, NPCEntity)` only from the normal native NPC right-click callback. These APIs are inspected at exact Cobblemon source commit [`b79dbcca802e10fb7eda89c568a874f7891a2d28`](https://gitlab.com/cable-mc/cobblemon/-/tree/b79dbcca802e10fb7eda89c568a874f7891a2d28); see [interaction registration](https://gitlab.com/cable-mc/cobblemon/-/blob/b79dbcca802e10fb7eda89c568a874f7891a2d28/common/src/main/kotlin/com/cobblemon/mod/common/api/npc/configuration/NPCInteractConfiguration.kt) and [native NPC battle builder](https://gitlab.com/cable-mc/cobblemon/-/blob/b79dbcca802e10fb7eda89c568a874f7891a2d28/common/src/main/kotlin/com/cobblemon/mod/common/battles/BattleBuilder.kt). This is a fixture-owned API binding, not restoration of the absent built-in `npc.start_battle` MoLang function, a substituted third-party trainer addon, or a product dependency. Its source is included only with `crmpTrainerOnly=true`; it never enters the delivered CRMP JAR. Compiler-only Kotlin classes come from the exact pinned KFF archive and are not uploaded.

An original small datapack defines a real native NPC using Cobblemon's bundled `standard` appearance and one level-5 Magikarp. The client aims at that NPC and presses/releases the registered right mouse input. The binding records the normal Minecraft interaction-packet/NPC callback stack and the native battle UUID. The independent server observer requires actual `PLAYER` and `NPC` actors and `isPvN=true`; the client must receive native `battle.pvn.default` music. Neither observer fabricates battle state or music events. Native Forfeit plus its confirmation must produce `FORFEIT` and clear the real client battle. The binding has no battle-end or sound hooks.

During battle the fixture changes daytime plains to nighttime beach. The first returning ambient source must be `crmp_local:plains_night`, with zero stale ambient sources/samples, overlapping music, or vanilla playback after CRMP ownership. Vanilla negative controls run during the native trainer battle and after return. New pre-interaction, battle, changed-context, Forfeit-confirmation and return PNGs wait for three completed `RenderFrameEvent.Post` frames while holding the current phase/input, so the recorded screen has actually rendered. Earlier limited PvP frames remain unchanged and correctly scoped.

One `crmp-evidence-<run>-<attempt>` artifact consolidates the exact JAR, retained evidence, new original PNGs, binding/registry records, source/channel observations and logs. API registration/dispatch, server state, file hashes and audio observations have **no screenshot**; pictures establish visual context only. All music is newly generated original CC0 short fixtures. Real private recordings, human listening, physical audio hardware, the complete Unyielding/FancyMenu pack and third-party trainer-addon parity remain outside this test. The completed result above closes the native trainer-Forfeit gap for this supported fixture binding only; it does not add a trainer integration to the production mod.

### Native exits continuation

**Completed result:** [run 46850547033, attempt 1](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46850547033) passed on harness commit `39b0841a39919c2d1f0bb7982727128f57ced480`, using the unchanged beta.3 JAR below. [Artifact `crmp-evidence-46850547033-1`](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46850547033/artifacts/15588619998) is 9,181,814 bytes, SHA-256 `d938e15bcc711fda684abee231a99e9746b0bca02871bae9efcf336c6db631a9`. It contains 19 new original PNGs and all 43 retained originals. The production JAR was neither rebuilt nor changed; prior passing suites were not repeated.

| Native case | Authoritative exit | Client observations | First returning source | Stale / overlapping / vanilla-after-ownership samples |
|---|---|---|---|---|
| Wild Run followed by 27.44 blocks of actual forward/sprint movement | `FLED` | 451 channel samples | `crmp_local:plains_night` | 0 / 0 / 0 |
| PvP Forfeit with confirmation, challenger | `FORFEIT` | 498 channel samples | `crmp_local:plains_night` | 0 / 0 / 0 |
| Same PvP battle, second real client | `FORFEIT` | 474 channel samples | `crmp_local:plains_night` | 0 / 0 / 0 |

Both PvP clients and the dedicated registry observed battle UUID `3022399b-11c6-4d52-af5b-e28856e91bec`. Native wild battle UUID was `263831ba-be57-4c9b-86a2-d3eb4e279702`. The first returning source began two client ticks after the last sampled playing battle channel in each trace. Server tick p95 was 6.28 ms for the wild fixture and 8.59 ms for PvP; observed maximum ticks were 165.21 and 369.00 ms respectively. These measurements cover only the short disposable fixture, including startup, and are not full-pack performance or load guarantees. The exact dependency pins were rechecked live: Cobblemon `1.8.4+1.21.1` / `xsVHrAsY`, Kotlin for Forge `5.13.0` / `9ZlVvei8`.

**Visual review and gaps:** original wild Run/walking/exit frames and both PvP battle, night-context, Forfeit and ambient-return frames show the real game. Two early primary-client PvP captures have narrower scope: `pvp-forfeit/primary/pre-ambient.png` still shows the last loading-terrain frame, and `pvp-forfeit/primary/interaction-wheel.png` shows the world before that overlay rendered, despite the paired current-screen state. They are preserved unchanged and are not visual proof of the intended pre-ambient/wheel UI. The peer's interaction-wheel frame and both challenge/accept frames do show those real controls. No passing job was rerun to replace images. Trainer was **not exercised in that earlier run** because of the recorded pinned native entry-point gap; no screenshot exists for that source/binary eligibility check. The separately authorized trainer continuation above now covers native Forfeit using its supported fixture binding. All audio assertions use engine/channel observations and original CC0 fixtures, not human hearing or Anya's private recordings. The complete Unyielding/FancyMenu pack and physical audio hardware remain unverified.

An explicit `[battle-cases]` continuation reuses the exact beta.3 binary from green [run 46834333650](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46834333650), product `60128be9aeade136d8dbe5ab55cb435e77d27312`, SHA-256 `a35dbe21cc479a8783d5bffcbc52b24e850c4623d5948df02dbac782d8905e80`. It retains all 43 original captures and completed tests without rerunning the wild-victory/menu/default suites. Only the separate probe is compiled; every new participant and dedicated server loads the exact packaged JAR. Production sources, resources and candidate tests must remain unchanged. The `build.gradle` changes configure separate probe runs, including a second real client, and do not rebuild the product.

The new wild case uses the normal R challenge and visible Run action, then holds the registered forward/sprint inputs to walk beyond the native fleeing distance. It must end with the authoritative `FLED` result; no teleport or administrative battle stop ends it. The new PvP case uses two real clients: R, the interaction wheel, challenge/accept screens, and native Forfeit confirmation. Both must observe the same server battle UUID and return to ambient after `FORFEIT`. During each battle the disposable context changes from daytime plains to nighttime beach. Every participant must first return to `crmp_local:plains_night`, with no old ambient source/sample, no simultaneous music channels, and no vanilla channel after CRMP takes ownership. Both native battle and post-battle negative controls attempt vanilla playback. Short original CC0 tones override every exercised native soundtrack event; no private recording is supplied.

Trainer eligibility in that earlier run was checked against the exact pinned Cobblemon 1.8.4+1.21.1 dependency and its [source commit](https://gitlab.com/cable-mc/cobblemon/-/tree/b79dbcca802e10fb7eda89c568a874f7891a2d28). The bundled example NPC dialogue calls `npc.start_battle`, but the function is absent from the three function providers attached by `NPCEntity.asMoLangValue`; the normal R handler accepts player and Pokémon targets, not NPCs. That previous fixture contained no trainer integration. Its retained `trainer-capability.json` records this historical nonvisual gap; it is **not a trainer battle pass**, and no addon or direct battle-state adapter was substituted in that run. Native nonwild battle UI exposes Forfeit rather than the wild Run action.

One `crmp-evidence-<run>-<attempt>` artifact holds the unchanged JAR, all retained originals, new original per-participant PNGs, native registry observations, dependency pins, process logs, and independent source/channel reviews. Each image identifies its actual run, harness commit and packaged product hash. The evidence index reports supported-case success separately from the trainer gap. Server lifecycle, audio-state assertions, dependency eligibility and file hashes have **no screenshot**; paired client images show UI/context only. OpenAL null output is not human listening, hardware, full Unyielding, FancyMenu or private songpack verification. Until a hosted run completes, these instructions describe the proposed checks, not passing results.

An explicit `[battle-fix]` commit on the authorized branch builds the beta.3 candidate and runs only the five focused transition/interruption tests plus a real Cobblemon wild battle on that exact packaged JAR. Both the dedicated server and client load the audited JAR, with separate observer/driver classes excluded from the deliverable. The free `ubuntu-24.04` runner uses Java 21, Minecraft 1.21.1, NeoForge 21.1.249, Cobblemon 1.8.4+1.21.1 and Kotlin for Forge 5.13.0. Dependency sizes and hashes are checked against the pinned official Modrinth versions during the run.

The driver reaches the ordinary player entry point: target a wild Pokémon, press the registered challenge key, select Fight and Thunderbolt, and reach an actual victory. During battle the disposable server changes daytime plains to nighttime beach. The first returning ambient source must be `crmp_local:plains_night`; any old ambient source or playing channel after battle starts fails the run. Actual NeoForge source events and OpenAL channel observations additionally require zero simultaneous music sources throughout, and zero vanilla music channels from the first CRMP source across title menu, ambient, battle and return. A vanilla menu source observed during initial loading before CRMP begins playback is retained separately; it must be stopped before CRMP plays. Short synthesized CC0 tones replace all exercised soundtrack audio. OpenAL uses its null output device, so this is not a human listening test.

The workflow downloads pinned artifact `15569912760` from [run 46809511208](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46809511208). Its beta.2 trace already shows the defect: the old daytime track played for 39 observed ticks before the correct nighttime source. This original trace, 34 original screenshots, and the earlier 78 passing unit results are retained unchanged with their original commits/runs. They are historical evidence, not new-candidate passes; completed jobs are not rerun to reproduce them.

One `crmp-evidence-<run>-<attempt>` artifact contains the new exact JAR, five-test reports, `battle/return-regression.json`, original new client PNGs, paired observations, and retained historical evidence. `EVIDENCE.md` and `evidence-index.json` identify every capture's actual run, source commit and JAR. Nonvisual checks have no screenshot. The eight new visual checkpoints cover title menu, daytime ambient, active battle, changed context during battle, move menu, selected attack, nighttime ambient return and title-menu return. A successful workflow and complete evidence are required before claiming the fix verified.

The private songpack, physical audio output, full Unyielding/FancyMenu configuration and PvP/trainer/flee outcomes are outside this targeted regression. Prior reload, import, migration, persistence, cache and transfer results retain their earlier scope.

### Reusing the completed beta.3 build

[Run 46833256843](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46833256843) built and audited the 950,191-byte beta.3 JAR at source commit `60128be9aeade136d8dbe5ab55cb435e77d27312`, SHA-256 `a35dbe21cc479a8783d5bffcbc52b24e850c4623d5948df02dbac782d8905e80`, and passed all five focused tests. Its runtime failed at startup before CRMP's first source: one vanilla menu channel was observed, no overlap occurred, and no battle was reached. The original failure trace and PNG remain evidence of that scope, not a battle pass.

An explicit `[battle-fix-resume]` continuation downloads pinned artifact `15581400607`, verifies that production/build/unit-test inputs are unchanged, and reuses that exact JAR, audit and test reports. It compiles only the separate observer/driver and completes the unfinished runtime scenario. The observer records pre-ownership vanilla playback separately, still fails on any overlap, and forbids vanilla playback from CRMP's first source onward. The 35 preserved PNGs include the 34 earlier captures and the failed-startup capture; every original retains its actual run/source. New successful battle captures must come from the continuation's actual run and identify the original beta.3 JAR source separately from the harness commit.

### Pinned continuation of incomplete playlist verification

[Run 46733410383](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46733410383), product commit `fb86ebd759ea110932e7a0641b84aa5d00a14d11`, completed the build, all 78 unit tests, PCM implementation inspection, and the dedicated/client regression with all 12 original regression captures. Its playlist driver then rejected Minecraft's successful `fillbiome` reply because the reply said `biome entry/entries set` instead of containing the word `successfully`. That run did **not** complete the remaining playlist cases.

An explicit `[resume-playlist]` commit message selects a continuation path in the same workflow. It downloads only pinned artifact `15534182233` (`crmp-evidence-46733410383-1`), verifies the original 950,141-byte beta.2 JAR against SHA-256 `ff450e9f8a81cb6d1fb080cf37f179e2d3b4b193ce4ff6efe0888cde248b2c04` and its manifest source commit, and rejects changes to production sources, test inputs, build configuration or the original audio generator. The completed build, tests, regression and PCM checks are reused; they are not rerun merely to reproduce evidence. The original JAR is not rebuilt. Gradle may compile the separate probe and unchanged source-based playlist server to finish the incomplete runtime checks.

Only the stale `build/ci/playlist/` output is cleared for a fresh cold-start case. Original successful results and all 12 original PNGs retain their original source/run provenance; the original audit and index are also preserved. The consolidated artifact identifies which files came from run 46733410383 and which playlist observations came from the continuation. New playlist records distinguish the product's manifest commit from the actual test harness commit and run. A final checksum pass rejects alteration of preserved evidence or the original JAR. Normal pushes without the marker still execute every configured gate.

## Automated evidence

The workflow runs:

1. Strict-schema/rule/weight/default mapping tests.
2. Atomic persistence, invalid update, rollback and failure-injection tests.
3. Client transition, cache/hash/reuse/size/traversal/download failure tests.
4. Server import/path/host-policy/edit tests.
5. A real NeoForge dedicated server with CRMP and a disposable flat world.
6. A real headless client that plays title music, verifies a vanilla music attempt is blocked, joins as a non-operator, verifies its apply attempt cannot change the profile, then receives an operator-applied live revision.
7. A full client resource reload, invalid server update retention, rollback and subsequent login by a separate fresh client.
8. A real original Ogg bundle seeded into the production hash cache, full decoding and Minecraft custom resource-pack activation, same-hash rule edits without reload, deliberate silence, and a real HTTPS request rejected for a manifest-size mismatch while the previous profile remains playable.
9. Runtime rule-evaluation and dedicated-server tick timing, recorded with the environment.
10. A separate packaged-client probe for local songpack defaults, actual MP3 decoding, player selection, migration and rejected input, described below.
11. Read-only `javap` inspection of Minecraft's `SoundBuffer` and `Channel` on the actual Gradle-resolved classpath. `build/ci/pcm-ownership.json` records relevant allocation/free and stream-consumption instructions. This is implementation evidence with no screenshot, not a replacement for the streaming runtime checks.
12. An audit of the exact delivered JAR: SHA-256, byte count, ZIP CRC, required assets, eight original Ogg examples, and exclusion of all CI harness classes. The approved third-party exception is the unmodified JLayer 1.0.1 decoder, its jar-in-jar metadata, matching source archive and LGPL notices. The audit checks that bundle explicitly and rejects unexpected nested code, executable payloads and soundtrack files. The production JAR does contain this documented third-party decoder; it is not a third-party-code-free archive.

Read `build/ci/hosted-smoke-summary.json`, `build/ci/playlist/playlist-smoke-summary.json`, phase-marker JSON, test XML, process logs and `build/ci/archive-audit.json` from the specific workflow artifact. Only a run whose required steps succeed establishes the corresponding coverage.

### Packaged-client playlist checks

`scripts/playlist_smoke.py` creates 32 short, original sine-wave MP3s in the hosted runner. They use the real v4 pack's 32 safe aliases and the exact metadata-only `src/test/resources/legacy/unyielding-v4/ReactiveMusic.yaml` fixture, with 92 ordered entries. The synthetic ZIP has a newly generated manifest containing only these fixture recordings' hashes. The private recordings, private archive and original soundtrack manifest are never copied into the repository or hosted artifacts. Generated MP3 files and their ZIPs also stay outside the uploaded evidence; their provenance and test results are retained.

The production JAR built by this run is copied into each disposable playlist client's `mods/` directory. A separate `packagedProbe` source set, registered as `crmp_probe`, supplies the test driver. The run's classpath gate rejects production source output and external JLayer dependencies. Each client then checks the actual FML-loaded CRMP mod file against the exact deliverable's SHA-256 and resolves the decoder supplied by that JAR. These playlist clients therefore exercise the packaged mod, including its nested decoder. The probe is absent from the deliverable. The dedicated server used by the probe and the older regression clients use development classes from the same tested commit; they are labelled separately.

The packaged-client cases are:

| Case | Required assertions |
|---|---|
| Cold start with the exact-named local ZIP | Automatic mode imports all 32 synthetic MP3s, selects local Unyielding over an untouched revision-zero server default, and keeps title music separate from world music. No world fallback voice may start before first-run selection resolves. |
| First world track and biome change | In a real daytime plains context, the source playlist selects `pewter`; changing the disposable region to `minecraft:beach` selects `time_gear`. Returned MP3 PCM must increase. This runtime beach fixture is vanilla beach; exact source ordering and modded biome strings are also covered by the rule tests. |
| External music | A real original CRMP sound played through the external-music path stops ambient MP3 playback; the playlist resumes afterward. This is a synthetic external-music event, not a Cobblemon battle-engine test. |
| Live server and deliberate local choice | Automatic mode accepts an intentionally applied server revision. Pressing the actual Unyielding button then overrides it with the local playlist and reuses verified audio without repeating all MP3 validation. |
| Switch and fresh restart | The actual Standalone fallback button changes playback. A fresh Minecraft process, using the unchanged client directory, must retain that deliberate selection. |
| Untouched beta.1 migration | The frozen beta.1 JSON resolves to automatic local Unyielding when the ZIP is present; the original JSON bytes remain intact. |
| Edited beta.1 selection | A deliberately edited JSON remains Custom JSON; the original bytes are preserved. |
| Missing local ZIP | Automatic mode resolves to the clearly identified Standalone fallback. |
| Corrupt local audio | A valid synthetic ZIP and matching hash manifest contain deliberately invalid `pewter.mp3` data. The production MP3 validator must reject it, show an error and retain the selected mode while using fallback. |

The plain JVM tests additionally cover the full source ordering and import/cache bounds without loading Minecraft. Their results have no in-game screenshots. Packaged-client observations, migration assertions and decoder counters are recorded in the paired playlist JSON; a screenshot alone does not establish them.

## Original screenshots and one evidence artifact

The hosted verification run uses one artifact named `crmp-evidence-<run-id>-<attempt>`. It includes the exact JAR, audit, logs/results, original PNGs, a readable `build/ci/EVIDENCE.md`, and a machine-readable `build/ci/evidence-index.json`. It requires 26 original captures: 12 for the source-based regression and 14 for the packaged-client playlist cases.

The CI-only client harness captures Minecraft's unmodified framebuffer before publishing the corresponding phase result, so the driver cannot start the next connection, resource reload, or administrator change before that capture finishes. World checkpoints wait for an unobstructed world view. No captions, crops, retouching, generated images, or private packs are inserted into the originals. Scenario names and provenance are kept in the index and paired JSON.

### Source-based regression: 12 captures

These originals are under `build/ci/screenshots/`. They show clients launched from development classes from the tested commit, with the CI harness excluded from the associated JAR. Do not describe these 12 captures as a direct packaged-JAR launch.

| Capture | Scenario |
|---|---|
| `online-menu.png` | First client's title menu before connecting |
| `online-ready.png` | Connected world after the non-operator apply denial |
| `online-applied.png` | Connected world after the live preset applies |
| `online-reload.png` | World view after resource reload completion |
| `invalid-kept.png` | World context while the last good revision is retained |
| `online-rollback.png` | World context after rollback synchronization |
| `cached-audio.png` | World context after custom cached audio activates |
| `cached-rules.png` | World context after a rule-only update |
| `failed-audio-kept.png` | World context after a failed audio transfer |
| `explicit-silence.png` | World context while the silence rule is active |
| `late-menu.png` | Fresh later client's menu before connecting |
| `late-joined.png` | Fresh later client in the world with the current revision |

### Packaged-client playlist probe: 14 captures

These originals are under `build/ci/playlist/screenshots/`. Their paired result records identify the exact production JAR actually loaded by FML and the separate CI probe's scope.

| Capture | Scenario |
|---|---|
| `cold-menu.png` | First startup with imported local playlist and separate title music |
| `cold-plains.png` | World context for actual daytime plains selection and MP3 playback |
| `cold-beach.png` | World context for the source playlist's dedicated beach slot |
| `cold-external-yield.png` | Ambient playlist yields to the synthetic external-music event |
| `cold-resumed.png` | Local MP3 playback resumes after external music stops |
| `cold-server-live.png` | Automatic mode follows a deliberately applied server revision |
| `cold-preset-screen.png` | Actual player-side preset switch before local selection |
| `cold-explicit-local.png` | Deliberate local Unyielding selection overrides the server preset |
| `cold-switched.png` | Standalone fallback switch completed through the actual screen |
| `restart-preset-screen.png` | Fresh process preserves the deliberate Standalone selection |
| `migration-preset-screen.png` | Untouched beta.1 defaults migrate to automatic local selection |
| `edited-preset-screen.png` | Edited beta.1 defaults remain Custom JSON |
| `missing-preset-screen.png` | Missing local pack is clearly reported with fallback |
| `corrupt-preset-screen.png` | Corrupt MP3 input is rejected with a visible status |

Each original PNG has a SHA-256, dimensions, scenario and capture time, paired with its source commit and Actions run/attempt. The index identifies the associated JAR's exact SHA-256 and requires each packaged-client capture's loaded-JAR checksum to match the archive audit. The runtime scopes remain explicit in the index and phase records.

Screenshots show **visual context and the real preset UI only**. Playback, silence, overlap suppression, transfers, validation, migration and revision correctness require the paired JSON/logs. Unit checks, dedicated-server checks, classpath checks, archive audits and `javap` inspection have **no screenshot**. A successful smoke run with missing required captures fails the evidence-index step; a failed run keeps available evidence and identifies what is absent. Whole-run runtime measurements include framebuffer/PNG capture overhead and must be labelled accordingly.

Keep each set of original captures together with its actual run provenance. A pinned continuation may consolidate untouched originals from the completed baseline with new playlist captures, but it must explicitly identify reuse and must never relabel an old image as a new capture. A separate visual demo must identify its own run and scope and cannot stand in for an earlier headless test. Only synthetic CI accounts, a disposable world, Minecraft/NeoForge UI, and original CRMP assets are used; no user worlds, player data, credentials, or private soundtrack assets belong in the artifact.

### Preserved completed baseline: no screenshots

[Run 46508333520](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46508333520) tested commit `35191bf643d9c91f1064a5c16abfc4c2a2426363`. Its existing artifact is `crmp-test-35191bf643d9c91f1064a5c16abfc4c2a2426363`, and its exact JAR SHA-256 is `861593a2dbc8344694eca786b3242670239ed46f0d5360b12b8464017b5ec96e`.

That completed run has 54 passing automated tests, dedicated-server and two headless-client results, logs, and the archive audit. **It contains no screenshots.** Preserve and link that evidence without rerunning it merely to repeat the checks or attach later images. Screenshot support first appeared in an unexecuted `[skip ci]` update. Neither that update nor the old green run validates the beta.2 playlist, packaged-probe or capture changes; those require their own successful hosted run.

## Limits of those results

The automated clients use Mesa software rendering and OpenAL's null audio driver. Successful runtime assertions establish that Minecraft accepts and runs the expected streaming voice and rejects the tested overlap paths. They do not constitute a human listening test or a measurement of Anya's hardware. MP3 fixture success does not verify decoding, audible balance or playback of Anya's actual private recordings; those recordings are not used by hosted tests.

Minimal hosted runtime tests do not contain the full Cobblemon Unyielding modpack. Cobblemon's recognizable battle music compatibility, FancyMenu interactions, dimension-specific heightmap/time quirks, shader behavior and listening balance need a separate authorized full-pack test. This work does not install or launch the user's pack.

Downloader tests use controlled transports for precise truncation, corruption, size and bandwidth failures. An actual administrator's future audio host, TLS service, bandwidth and permissions cannot be verified before that host and bundle are supplied. The delivered mod contains original fallback Ogg examples and the licensed decoder; private local songpacks remain separately supplied files. Hosted fixture MP3s are not included in the evidence artifact.

No CurseForge/Modrinth submission, release publication, default-branch merge or live installation is performed by this workflow.

