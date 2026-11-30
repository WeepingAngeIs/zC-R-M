# Cobblemon Reactive Music Presets

A standalone Minecraft **1.21.1 / NeoForge 21.1.249+** client/server music mod made for Anya's Cobblemon Unyielding mapping style. Test version **0.1.0-beta.1**. Java 21.

The client plays music; the server distributes validated rules. It works without a server connection and without Cobblemon installed. The bundled Cobblemon-first preset includes eight **original procedurally generated example ambiences**. Commercial Pokémon music is not included. `route_111` and `rainbow_beach` are mapping slot names referencing the requested assignments, not copies of those compositions.

This is a separate scheduler and replaces Reactive Music in a test profile. The loader prevents both schedulers from running together. No existing instance, server, or world is modified by this repository or its hosted tests.

## Default behavior

- Desert and savanna share the same daytime pool.
- Beaches have their own pool.
- Underwater and deep-underground rules outrank ordinary surface biome rules.
- Nighttime has an eerie original pool, including unmatched biomes; daytime/town pools cannot leak into the night fallback.
- Menu music starts from the local profile independently of the server.
- Dimensions have explicit rules, with complete world fallbacks.
- Explicit silence suppresses music without enabling a vanilla fallback.

The default rules are in [`src/main/resources/presets/cobblemon.json`](src/main/resources/presets/cobblemon.json). Copy and edit the JSON to replace examples with private sound events. See [preset format](docs/PRESETS.md), [admin and audio guide](docs/ADMIN.md), and [test scope](docs/TESTING.md).

## Live administration

Authorized operators (permission level 2 or above) can validate/import/apply human-editable JSON, edit rules, and roll back live. Commands report errors. Only a fully validated server revision becomes current. Online clients and new logins receive the current revision.

```
/crmp status
/crmp validate my-preset.json
/crmp apply my-preset.json
/crmp import my-preset.json
/crmp rollback
/crmp edit rule_id priority 900
/crmp edit rule_id volume 0.8
/crmp volume 0.8
```

Files belong in `config/crmp/presets/` on the server. File reads, parsing, validation and persistence use a bounded background worker. Commands cannot import arbitrary filesystem paths. Clients cannot submit download URLs.

## Audio changes

Small rule-only revisions travel over the mod channel independently of audio. Optional private audio uses one admin-approved HTTPS ZIP bundle with a declared SHA-256 and byte size. A client downloads and validates it in the background, mounts a sanitized Minecraft resource pack, reloads resources, and only then activates the candidate. A failure retains the previous playable profile. Reusing an audio hash reuses its verified cache and does not download on every join.

For new custom audio, use `assets/crmp_custom/sounds.json` and Ogg Vorbis files under `assets/crmp_custom/sounds/`. No executables or third-party mod code are bundled or fetched. Details and limits: [ADMIN.md](docs/ADMIN.md).

## Hosted verification and deliverable

The isolated `feature/cobblemon-presets` branch builds on standard free GitHub-hosted Ubuntu runners in this public repository. Compilation, tests, original example audio generation, and disposable Minecraft runtime probes run there. No local build or installation is part of this work.

Each workflow artifact contains the exact JAR, SHA-256/byte audit, unit results, runtime probe output and logs. A green build is not a promise about a mod-platform review or every combination of third-party mods.

Future verification also collects original in-game PNGs and a scenario/provenance index in one `crmp-evidence-<run-id>-<attempt>` artifact. The completed baseline run has no screenshots; its results remain linked separately from the unexecuted screenshot-harness update. See [screenshot scope and baseline evidence](docs/TESTING.md#original-screenshots-and-one-evidence-artifact).

## Source provenance

The mod is written fresh. NeoForge and Minecraft are dependencies, not redistributed implementation code. The example audio is generated entirely from [`scripts/generate_audio.py`](scripts/generate_audio.py), with no recordings, soundtrack excerpts, or commercial melodies. The JAR contains `EXAMPLE_AUDIO_PROVENANCE.json`. Private tracks remain the administrator's separately supplied content.
