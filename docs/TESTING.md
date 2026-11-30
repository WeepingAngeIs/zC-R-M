# Verification scope

All compilation and test execution are restricted to the repository's free, standard GitHub-hosted Ubuntu runner. The `scripts/hosted_smoke.py` script refuses a local invocation. No existing player instance, server, or world is used.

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
10. An audit of the exact delivered JAR: SHA-256, byte count, ZIP CRC, required assets, eight original Ogg examples, no third-party implementation classes, no executable payloads, and exclusion of the CI harness.

Read `build/ci/hosted-smoke-summary.json`, phase-marker JSON, test XML, process logs and `archive-audit.json` from the specific workflow artifact. A failed build may still upload diagnostic files; only a run whose required steps succeed establishes the corresponding coverage.

## Original screenshots and one evidence artifact

The next hosted verification run uses one artifact named `crmp-evidence-<run-id>-<attempt>`. It includes the exact JAR, audit, logs/results, original PNGs under `build/ci/screenshots/`, a readable `build/ci/EVIDENCE.md`, and a machine-readable `build/ci/evidence-index.json`.

The CI-only client harness captures Minecraft's unmodified framebuffer before publishing the corresponding phase result, so the driver cannot start the next connection, resource reload, or administrator change before that capture finishes. World checkpoints wait for an unobstructed world view. No captions, crops, retouching, generated images, or private packs are inserted into the originals. Scenario names and provenance are kept in the index and paired JSON.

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

Each original PNG has a SHA-256, dimensions, scenario, and capture time, paired with its source commit and Actions run/attempt. The index also identifies the related packaged JAR's exact SHA-256. Runtime probes launch the development classes from that commit with a CI-only harness; the harness is excluded from the packaged JAR. Do not describe the probe as directly launching the packaged JAR.

Screenshots show **visual context only**. Playback, silence, overlap suppression, transfers, validation, and revision correctness require the paired JSON/logs. Unit checks, dedicated-server checks, and archive audits have **no screenshot**. A successful smoke run with missing required captures fails the evidence-index step; a failed run keeps available evidence and identifies what is absent. Future whole-run runtime measurements include framebuffer/PNG capture overhead and must be labelled accordingly.

Keep original captures from this same run together. A separate visual demo must identify its own run and scope and cannot stand in for an earlier headless test. Only synthetic CI accounts, a disposable world, Minecraft/NeoForge UI, and original CRMP assets are used; no user worlds, player data, credentials, or private soundtrack assets belong in the artifact.

### Preserved completed baseline: no screenshots

[Run 46508333520](https://github.com/WeepingAngeIs/zC-R-M/actions/runs/46508333520) tested commit `35191bf643d9c91f1064a5c16abfc4c2a2426363`. Its existing artifact is `crmp-test-35191bf643d9c91f1064a5c16abfc4c2a2426363`, and its exact JAR SHA-256 is `861593a2dbc8344694eca786b3242670239ed46f0d5360b12b8464017b5ec96e`.

That completed run has 54 passing automated tests, dedicated-server and two headless-client results, logs, and the archive audit. **It contains no screenshots.** Preserve and link that evidence without rerunning it merely to repeat the checks or attach later images. The screenshot-harness update is committed with `[skip ci]` and awaits a future hosted run; the old green run does not validate the new capture implementation.

## Limits of those results

The automated client uses Mesa software rendering and OpenAL's null audio driver. It proves that the Minecraft sound engine accepts and runs the expected streaming voice and that the vanilla overlap probe is rejected. It is not a human listening test or a measurement of Anya's hardware.

Minimal hosted runtime tests do not contain the full Cobblemon Unyielding modpack. Cobblemon's recognizable battle music compatibility, FancyMenu interactions, dimension-specific heightmap/time quirks, shader behavior and listening balance need a separate authorized full-pack test. This work does not install or launch the user's pack.

Downloader tests use controlled transports for precise truncation, corruption, size and bandwidth failures. An actual administrator's future audio host, TLS service, bandwidth and permissions cannot be verified before that host and bundle are supplied. The artifact includes original audio and does not need an external host to work.

No CurseForge/Modrinth submission, release publication, default-branch merge or live installation is performed by this workflow.
