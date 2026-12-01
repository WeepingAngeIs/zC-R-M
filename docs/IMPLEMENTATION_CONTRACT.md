# Implementation contract

Target: Minecraft 1.21.1, NeoForge 21.1.249, Java 21. Mod id `crmp`, base package `dev.anya.crmp`.
Standalone replacement, no Reactive Music/Cobblemon hard dependency. Work only on supplied zC-R-M repository. All compilation, tests and audio generation run on free GitHub Actions; do not build or execute tests locally.

Beta.2 adds an independent player-selection contract: Automatic imports the exact locally supplied Unyielding songpack and its ordered legacy rules, an untouched beta.1 fingerprint migrates safely, explicit local choices persist, and configured server revisions remain live. `LegacySongpack.Playlist.select` owns first-match YAML evaluation; the JSON `RuleEngine` contract below is unchanged. See current behavior and bounds in `ADMIN.md`, `PRESETS.md`, and `TESTING.md`. Private recordings never enter GitHub or hosted artifacts; hosted MP3 tests use original synthesized fixtures.

## Ownership

- Core agent: `core/**` + core tests, schema/default-preset JSON. Pure Java/Gson, no Minecraft imports.
- Client agent: `client/**`, client-only resources/mixins if needed, secure audio downloader/cache and tests in own package. Playback and staging.
- Server agent: `server/**`, `network/**`, `Crmp.java`, server tests. Commands and revision sync.
- Root: Gradle/workflow, original audio generator/sounds, docs, integration smoke harness and review.

## Shared records (core agent implements exactly these)

`Preset(int schemaVersion, String id, String name, long revision, Settings settings, Map<String,Track> tracks, List<Rule> rules, AudioBundle audio)` with nested records:

- `Settings(boolean enabled, int contextPollTicks, int settleTicks, int minPlayTicks, int fadeTicks, int deepUndergroundY, int undergroundDepth, float masterVolume, boolean respectOtherMusic)`
- `Track(String sound, float volume)`; sound is full sound-event identifier.
- `Choice(String track, int weight, float volume)`
- `Rule(String id, int priority, boolean enabled, Match match, boolean silence, boolean force, int fadeTicks, int minPlayTicks, List<Choice> songs)`
- `Match(String screen, List<String> dimensions, List<String> biomes, List<String> biomeContains, List<String> biomeTags, String time, String weather, String depth, Boolean underwater)`
- `AudioBundle(String url, String sha256, long bytes)` (nullable bundle). HTTPS URL is ONLY set by authorized server admin, never a client request. One optional ZIP bundle containing `assets/crmp_custom/sounds.json` and `assets/crmp_custom/sounds/**/*.ogg`. No other namespace. Generated pack metadata uses pack_format=34.

Empty selector lists = any. Lists within field OR, fields AND; biome exact/partial/tag lists collectively OR. dimensions exact namespaced identifiers. Partial biome selectors MUST include namespace. screen any/world/menu; time any/day/night; weather any/clear/rain/thunder/snow; depth any/surface/underground/deep. Highest priority wins, file order breaks ties. Explicit silence is authoritative; missing tracks invalid, no vanilla fallback when active.

`MusicContext(boolean menu, String dimension, String biome, Set<String> biomeTags, boolean night, String weather, boolean underground, boolean deepUnderground, boolean underwater)`.

`PresetCodec.parse(String)` returns validated Preset or throws `IllegalArgumentException` with actionable errors. `PresetCodec.toJson(Preset)`, `PresetCodec.digest(Preset)`, `PresetCodec.defaults()` loads `/presets/cobblemon.json`. `PresetCodec.MAX_JSON_CHARS=131072`. Strict validation and finite limits, unknown fields rejected.

`RuleEngine.select(Preset, MusicContext)` returns matching Rule or null; `RuleEngine.choose(Preset, Rule, java.util.Random)` returns Choice (nullable silence). Helpers can be added, retain these signatures. Transition hysteresis belongs to client; force bypasses minimum play but not settleTicks.

`RevisionStore(Path directory)` stores `active.json` and `previous.json` atomically; `loadOrDefault()`, `commit(Preset)`, `rollback()` returning Preset. Calls on IO thread only; persistent state only changes after validation. synchronized methods, atomic file replacement; client uses distinct directory per server if persisted.

## Networking / integration contract

Common bootstrap `Crmp` constant `MOD_ID="crmp"`. Client-only bootstrap via `@Mod(value="crmp", dist=Dist.CLIENT)` or `@EventBusSubscriber(...value=Dist.CLIENT)` (no client class resolution on dedicated server).

Server agent supplies `network.PresetSyncPayload(String json, String digest)` and optional status payload. Use optional protocol channel version `1`, bounded strings, server-to-client handler delivered through common static `ClientBridge` with a registered `BiConsumer<String,String>` receiver. Default is no-op; client calls `ClientBridge.setReceiver(...)` in client init. No common imports client classes.

Client public entry point `client.ClientRuntime.receive(String json, String digest)` stages candidate on dedicated bounded IO executor and commits on main thread only after audio resources reload and verify. Server sync applies per login and all online after atomic server commit. Stale async revisions cannot overwrite newer ones. Rule-only revisions sharing audio hash do not trigger downloads or resource reload.

Server commands `/crmp status`, `/crmp validate <filename>`, `/crmp apply <filename>`, `/crmp rollback`, `/crmp edit <rule> ...` require permission level 2 for edits/import. Files confined to config/crmp/presets. Async validation/IO and errors back on server thread. HTTPS allowed host list config file, deny localhost/private endpoints. Server never downloads audio or accepts URLs from client payloads.

## Audio/cache policy

Original bundled sound event names: `crmp:menu`, `crmp:route_111`, `crmp:rainbow_beach`, `crmp:night`, `crmp:cave`, `crmp:underwater`, `crmp:dimension`, `crmp:explore`. Root generates original ambient phrases; reference names do not copy Pokémon melodies. `.ogg` streaming through Minecraft SoundManager.

Client downloads at <=256 KiB/s default, off thread. Max ZIP 32 MiB, unpacked 128 MiB, 512 entries, 16 MiB per file. SHA256 and exact declared bytes checked. HTTPS only, no credentials/non-443 port/redirects; reject loopback/private/link-local/multicast DNS results. Never execute downloaded files. Hash-keyed cache; validate reuse, no network if cached. Build sanitized resource pack; use Minecraft client resource reload, preserve selected packs and last-good preset+pack on failure. All URL changes are server-admin authorized. Local menu preset persists independently of remote server profile.

## Required evidence

Hosted unit coverage for selectors/priority/night/silence/weights/invalid updates/rollback/cache/failure/limits and real timing. Hosted dedicated-server and headless-client smoke desired, with disposable CI world only. Report unverified audio listening/full-modpack behavior explicitly; no local install or build.

