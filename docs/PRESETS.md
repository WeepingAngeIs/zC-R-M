# Preset format and precedence

Presets use strict UTF-8 JSON, schema version 1. Unknown fields, duplicate keys, wrong types, missing sound references, invalid namespaced IDs, nonfinite values and out-of-range settings are rejected with a JSON path in the error. Comments are not JSON; keep notes in adjacent documentation. Whitespace and indentation are editable.

The full starter is `src/main/resources/presets/cobblemon.json`. The server copies it to `config/crmp/presets/cobblemon.json`; the client keeps its independent profile at `config/crmp/client.json`.

## How a rule wins

1. Disabled rules do not participate.
2. The rule's context selectors must match. Different selector fields are combined with AND.
3. Exact biomes, partial biome selectors and biome tags form one combined OR group. A match in any of those three lists satisfies the biome group.
4. Of matching rules, the greatest numeric `priority` wins. Earlier file order breaks a priority tie.
5. A winning `silence: true` rule deliberately plays nothing. It is not a request to try a lower rule or vanilla music.
6. If no rule matches while the preset is enabled, CRMP remains silent and blocks vanilla music.

Default priorities:

| Priority | Rule |
|---:|---|
| 2000 | Local title menu |
| 1400 | Underwater |
| 1300 | Deep underground |
| 1200 | Underground |
| 1100 | Night |
| 1000 | Explicit dimensions |
| 900 | Storm |
| 800 | Rain or snow |
| 700 | Desert/savanna day, beach day |
| 100 | Daytime world fallback |
| 0 | Remaining world fallback |

This means underwater wins when a player is both submerged and underground. Night overrides ordinary surface biome and dimension music. Depth and underwater keep their own pools at night. The default contains no town track. A custom administrator can deliberately change the precedence by editing priorities.

## Matching fields

| Field | Values / meaning |
|---|---|
| `screen` | `menu`, `world`, `any`. Menu rules cannot use world selectors. |
| `dimensions` | Exact full IDs, such as `minecraft:the_nether` or `twilightforest:twilight_forest`. An empty list allows any dimension. |
| `biomes` | Exact full IDs, e.g. `minecraft:desert`. |
| `biomeContains` | A full namespace plus a partial path, e.g. `biomesoplenty:cherry`. Namespace matching is exact; the path contains the fragment. This cannot accidentally match another mod's namespace. |
| `biomeTags` | Actual tag IDs without `#`, e.g. `minecraft:is_beach` or `c:is_desert`. Uses the client's synchronized biome registry tags, including modded tags. |
| `time` | `any`, `day`, `night`. Night uses day-time ticks 13000 through 22999; the rest is day. |
| `weather` | `any`, `clear`, `rain`, `thunder`, `snow`. Thunder takes precedence over ordinary precipitation; snow depends on local biome precipitation. |
| `depth` | `any`, `surface`, `underground`, `deep`. Underground means covered from the sky and at least `undergroundDepth` blocks below the heightmap. Deep also requires Y at or below `deepUndergroundY`. Generic depth inference is disabled in dimensions with a ceiling, such as the Nether, whose roof would otherwise classify the entire dimension as a cave. |
| `underwater` | `true`, `false`, or `null`/omitted for either. Uses the player's submerged-eye state. |

Empty lists impose no restriction. A world-specific selector will not match the title screen. Dimensions with unusual heightmaps or fixed time can use explicit dimension rules with an appropriate priority.

## Rule example

```json
{
  "id": "private_desert_day",
  "priority": 700,
  "enabled": true,
  "match": {
    "screen": "world",
    "biomes": ["minecraft:desert", "minecraft:savanna"],
    "biomeContains": ["biomesoplenty:desert"],
    "biomeTags": ["c:is_desert", "minecraft:is_savanna"],
    "time": "day"
  },
  "silence": false,
  "force": false,
  "fadeTicks": 40,
  "minPlayTicks": 600,
  "songs": [
    {"track": "desert_a", "weight": 3, "volume": 1.0},
    {"track": "desert_b", "weight": 3, "volume": 1.0},
    {"track": "desert_other", "weight": 4, "volume": 1.0}
  ]
}
```

The 3:3:4 weights give the three choices 30%, 30%, and 40% probability on each selection. A 3:3 pool alone gives 50% each, because weights are relative to the pool. Define every choice in the top-level `tracks` map:

```json
"tracks": {
  "desert_a": {"sound": "crmp_custom:desert_a", "volume": 1.0},
  "desert_b": {"sound": "crmp_custom:desert_b", "volume": 0.8},
  "desert_other": {"sound": "crmp:route_111", "volume": 1.0}
}
```

The mod does not include the commercial Route 111 recordings. Add private files separately if you have permission to use them.

## Fades, volume, and stable boundaries

The default checks context every 20 ticks, requires a changed condition to stay stable for 40 ticks, holds ordinary rule changes for 600 ticks, and uses 40-tick fades. At normal 20 TPS these are 1 second, 2 seconds, 30 seconds, and 2 seconds. All values are editable. Initial title/menu playback starts without waiting through the normal boundary settle interval.

`force: true` bypasses the minimum hold for the incoming rule, but still honors the settle interval. Crossing a biome edge repeatedly therefore does not immediately restart the soundtrack. Rule updates are atomic, so a client never evaluates half an edited preset.

The controller owns one streaming music voice: fade out, stop, then fade in the next track. It does not layer two CRMP tracks during a transition. This uses sequential fades rather than a simultaneous crossfade. A zero fade is a hard transition.

Effective volume is the track's `volume` × the song choice's `volume` × `settings.masterVolume` × Minecraft's Music/Master sliders. Track and choice gains are 0–4; preset master gain is 0–1. The sound engine may clamp very large combined gains. Volume overrides do not normalize the source audio or alter its file.

## Limits

- Preset: 131072 characters; at most 256 rules and 512 named tracks.
- Each rule: at most 128 weighted choices; each weight 1–1000000.
- Each selector list: at most 128 entries.
- Context check: 1–1200 ticks; settle: 0–1200 ticks; fade: 0–1200 ticks; hold: 0–72000 ticks.
- The numeric revision is assigned monotonically by the server when applying or rolling back. The normalized JSON also has a SHA-256 digest.

Cobblemon battle compatibility yields ambient playback to recognizable battle sound events and other music when `respectOtherMusic` is true. It does not infer wild/trainer/legendary battle states or replace Cobblemon's battle scheduler.
