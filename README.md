# Cobblemon Reactive Music Presets

A standalone **Minecraft 1.21.1 / NeoForge 21.1.249 / Java 21** client/server music mod. Test candidate **0.1.0-beta.3**.

## Unyielding's local playlist is automatic

On first launch, CRMP looks for the player's existing file:

```
resourcepacks/Cobblemon-Unyielding-ReactiveMusic-UwU-v4.zip
```

This is a legacy **songpack**, not a Minecraft resource pack. Leave it as a ZIP; do not enable it through Minecraft's resource-pack menu. CRMP reads its `ReactiveMusic.yaml`, `MANIFEST.json`, `TRACK_ALIASES.txt`, and 32 MP3s directly, without the old Reactive Music mod. It verifies the source and every recording, prepares a private local cache asynchronously, and uses the source's actual ordered rules. It never uploads the ZIP or changes it.

The supplied v4 source contains **92 rules**, with its internal version reported as **2.3.6**. Desert and savanna day rules select `route111_desert`; the beach day rule selects `time_gear`; plains day selects `pewter`. The importer preserves the complete file and its precedence, including beach rules before generic cave/underwater rules. It does not replace those mappings with the earlier example preset. See [source semantics](docs/PRESETS.md#local-unyielding-songpack).

When the ZIP is missing, CRMP clearly reports **standalone fallback** and plays eight original example ambiences. These are not Pokémon recordings. The JAR and hosted evidence never contain Anya's soundtrack bytes.

## Choose and keep a player preset

Open **Mods → Cobblemon Reactive Music Presets → Config**, or run `/crmpclient preset` in a world. Choose Automatic, Unyielding (local ZIP), Standalone fallback, Custom JSON, or Server preset. The choice persists in `config/crmp/preset-selection.json`, independently of whether an import succeeds.

| Choice | World music |
|---|---|
| Automatic | Local Unyielding ZIP when present; a deliberately configured server revision can take over. An untouched beta.1 server default does not hide the local playlist. |
| Unyielding (local ZIP) | The local songpack, retaining this choice if the ZIP is temporarily missing or invalid. |
| Standalone fallback | The eight bundled original example tracks. |
| Custom JSON | The player's `config/crmp/client.json`, retaining edits. |
| Server preset | The current server revision, including an untouched default. |

An untouched beta.1 `client.json` migrates to Automatic by comparing its entire canonical preset with a frozen beta.1 fingerprint. Any field edit is retained as Custom. Existing saved selections always win. Invalid selection/config files are reported and retained; import failure never rewrites the source or replaces the saved choice.

Menu music stays independent of the server. The actual v4 file has no title-menu rule, so the original CRMP menu track remains separate. Its credits rule is preserved. Ambient playback yields to recognized other music, discs, and battle events; it does not replace Cobblemon's battle scheduler.

Beta.3 discards the suspended ambient selection when external music takes over. After a battle, it selects the player's current biome/time before starting a new voice, preventing the previous location's track from briefly replaying. Normal boundary settling still applies to subsequent context changes. See [verification scope](docs/TESTING.md#beta3-battle-return-regression) for the exact packaged-JAR test and retained historical evidence.

## Live server administration

Authorized operators (permission level 2 or above) can validate/import/apply editable JSON, edit rules, and roll back without restarting Minecraft. Online players and new logins receive valid revisions. Automatic and Server modes apply selected server updates; explicit local modes retain the player's choice and still receive the offered revision.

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

Server files belong in `config/crmp/presets/`. Invalid updates retain the last good state. Small rules sync separately from audio. New remote custom audio uses an administrator-approved HTTPS Ogg bundle, hash verification, bandwidth-limited staging, and Minecraft's resource-reload path. Clients cannot suggest arbitrary URLs. See [administration and cache limits](docs/ADMIN.md).

The separately editable [standalone JSON](src/main/resources/presets/cobblemon.json) supports dimension, biome ID/partial ID/tag, day/night, weather, depth, underwater, silence, weights, volume, fades and stable transitions. Its numeric priorities apply to JSON presets; the local legacy playlist retains its original first-match order.

## Hosted verification and exact deliverable

The isolated `feature/cobblemon-presets` branch builds and tests only on the existing free GitHub-hosted workflow. No local build, user-instance install, live/TEST change, merge, release, or publication is part of this work.

The workflow verifies dedicated-server/live-reload behavior and fresh client processes for local import, beta.1 migration, edited-config retention, switching, restart persistence, missing input, and corrupt input. Playlist clients load the **actual packaged JAR**, with an isolated test driver and no external decoder dependency masking its nested JLayer packaging. Hosted MP3 fixtures are newly synthesized tones using the exact rule text, never the private recordings.

One `crmp-evidence-<run-id>-<attempt>` artifact contains the JAR, SHA-256/size audit, results/logs, original in-game PNGs, and scenario/provenance index. Screenshots show game/UI context; audio and correctness assertions require the paired results. See [verification scope and preserved baseline](docs/TESTING.md).

## Audio and source provenance

The eight examples are generated from [the repository's original synthesis script](scripts/generate_audio.py), with no commercial recordings or melodies, and dedicated under [CC0-1.0](src/main/resources/LICENSE-EXAMPLE-AUDIO.txt). Their provenance ships in the JAR. An unmodified **JLayer 1.0.1** decoder is included as a separate nested library under its LGPL terms, together with notices, license texts and the matching source archive. Minecraft and NeoForge remain dependencies. Private soundtrack files are supplied locally by the player and are never distributed by this project.

Reactive Music is declared incompatible on the client to prevent two ambient schedulers overlapping. Minimal hosted checks do not establish compatibility with every full-pack interaction, a real listening test, or any mod-platform review outcome.
