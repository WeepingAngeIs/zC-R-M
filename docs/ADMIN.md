# Live administration and private audio

## Local versus server state

The client plays its own `config/crmp/client.json` at the title screen and on servers without CRMP. A CRMP server becomes authoritative for world music after its revision has been validated and prepared. Disconnecting restores the local profile. A server cannot replace the local title preset.

Client commands:

```
/crmpclient status
/crmpclient reload
/crmpclient enabled true
/crmpclient downloads false
```

Client options persist in `config/crmp/client-options.json`. Disabling downloads still permits already verified cached audio; a cache miss retains the existing playable profile. The default examples require no downloads.

## Server workflow

1. Edit a UTF-8 JSON file under `config/crmp/presets/`.
2. Run `/crmp validate name.json` to see actionable errors without activating it.
3. Run `/crmp apply name.json` (or `/crmp import name.json`).
4. Check `/crmp status` for the authoritative revision and online client staging/ready/failed reports.
5. Use `/crmp rollback` to make the previous stored profile current as a new revision.

Applying and editing require operator permission level 2 or above. The server's own console can administer it. Only simple `.json` filenames within the preset folder are accepted; traversal and symlinks are rejected. The client channel has no upload/import operation.

For quick changes, use `/crmp edit <rule-id> <field> <value>`. Fields: `priority`, `fade`, `hold`, `enabled`, `silence`, `force`, `volume`. Booleans use `true`/`false`; fade/hold are ticks. Changing rule volume changes the pool's choice gains. `/crmp volume <value>` changes the master gain. Full track/selector edits use JSON import.

The server validates and persists revisions on a bounded IO worker. A valid new profile replaces `config/crmp/server-state/active.json` and retains `previous.json`; an undo journal handles interrupted persistence. Invalid files do not replace the active state. The server sends small rule payloads to online clients and later logins. Clients activate independently after their audio is ready; a slow or failed client retains its previous playable revision rather than stopping other players' updates. This is atomic per client, not a requirement for all clients to switch on the same tick.

## Add private audio

Convert your authorized source tracks to **Ogg Vorbis**, at most five minutes per file. Keep them outside this repository unless you have redistribution permission. CRMP does not fetch or convert commercial soundtrack files for you.

The audio ZIP contains:

| Path | Content |
|---|---|
| `assets/crmp_custom/sounds.json` | Sound-event mapping shown below |
| `assets/crmp_custom/sounds/desert_a.ogg` | Your private audio |
| `assets/crmp_custom/sounds/beach.ogg` | Your private audio |

Example `sounds.json`:

```json
{
  "desert_a": {"sounds": [{"name": "crmp_custom:desert_a", "stream": true}]},
  "beach": {"sounds": [{"name": "crmp_custom:beach", "stream": true}]}
}
```

Use direct **HTTPS on port 443**, with a fixed `Content-Length`, no redirects, and a valid public TLS certificate. Prefer a stable host you control. The client validates and pins the resolved public address while retaining TLS hostname checks; private, loopback, link-local, multicast and otherwise restricted destinations are rejected. Signed URL query parameters are allowed, but embedded username/password credentials and fragments are not.

Add the exact hostname to the server's `config/crmp/allowed-audio-hosts.json`:

```json
{"allowedAudioHosts": ["music.example.org"]}
```

Then add the audio manifest to the preset. Replace the example hash and byte count with the actual ZIP values; a dummy manifest will be rejected or fail verification.

```json
"audio": {
  "url": "https://music.example.org/private-pack-v1.zip",
  "sha256": "ACTUAL_LOWERCASE_64_CHARACTER_SHA256",
  "bytes": 123456
}
```

The server reloads the host policy while validating an apply. It never fetches audio. Only administrator-authored preset metadata can select a URL; client status packets cannot suggest or cause downloads.

## Staging and cache

Downloads run on a bounded client background worker, throttled to 256 KiB/s. The client checks the exact declared size and SHA-256 before accepting the archive. A sanitized resource pack is constructed with only the approved custom sound namespace, streamed Ogg files, and generated pack metadata. Minecraft's normal resource-pack reload activates those resources. All referenced sound events must exist before the new rules commit.

Limits: 32 MiB compressed bundle, 128 MiB total extracted content, 16 MiB per audio file, 512 ZIP entries, 256 sound events, 64 file references per sound event, and a five-minute decoded duration limit per track. ZIP traversal, duplicate files, unrelated namespaces/assets, executables, unsupported sound indirection and invalid Ogg data are rejected.

Cache lives under `crmp-cache/audio-v1` in the game directory, keyed by hash and cache format version, with a 512 MiB budget protecting current, previous and local-profile audio. Unchanged hashes reuse verified data on later joins. Small rule edits with the same installed audio do not trigger a resource reload or re-decode. If downloading, verification, decoding or reload fails, the client keeps the previous playable profile and reports the failure through `/crmpclient status` and the server status. A new candidate supersedes stale work so an old download cannot commit after a newer revision.

The normal Minecraft resource reload can briefly interrupt audio and render a loading overlay. CRMP performs download/verification outside the tick, but the game itself still needs its standard resource reload; this is not a claim of a zero-frame-cost audio replacement.

## Existing resource packs and mod compatibility

You can refer to already-installed sound events using their full namespaced IDs without a remote bundle. The client verifies the IDs before activation. CRMP suppresses vanilla music while enabled and yields to other recognized music/discs/battle events when configured. It does not globally suppress every sound-producing mod. FancyMenu or another independent external music engine needs separate testing/settings, because it may play outside Minecraft's music events.

Reactive Music itself is declared incompatible on the client to prevent two independent ambient schedulers from overlapping. The mod remains independently usable without Cobblemon. Never infer whole-modpack compatibility from the minimal hosted runtime checks.
