# Server administration

CRMP can run on a dedicated NeoForge server and on clients. The server stores and distributes rules; clients play music. The protocol is optional, so a client without CRMP can join but will not receive its soundtrack rules.

Since beta.2, each player has a persistent preset choice. Automatic uses a local Unyielding ZIP when present and ignores only the exact untouched revision-zero example served by beta.1; a deliberate operator apply/edit produces a new revision and is honored after staging. Server mode follows all revisions. Explicit Unyielding, Standalone and Custom modes retain their local music while receiving the offered revision without downloading its audio. A `ready` report can therefore mean “received; local preset selected,” rather than that the server soundtrack is playing. Title-menu music always stays local.

## Files

On first server start CRMP creates:

- `config/crmp/presets/cobblemon.json`: editable starting preset, copied from the bundled example.
- `config/crmp/allowed-audio-hosts.json`: exact HTTPS audio host allowlist, initially empty.
- `config/crmp/server-state/active.json`: current accepted preset.
- `config/crmp/server-state/previous.json`: previous accepted preset, created after the first change.

Edit or add `.json` preset files in `config/crmp/presets`. Import commands accept simple filenames, not URLs or paths. Symbolic links, parent-directory components, invalid UTF-8 and oversized input are rejected. Presets are limited to 131,072 characters.

## Commands

| Command | Result |
| --- | --- |
| `/crmp status` | Current name, revision, digest and pending operations. Operators also see each client's sync result and the most recent error. |
| `/crmp validate cobblemon.json` | Validate the candidate and audio host policy without applying it. |
| `/crmp apply cobblemon.json` | Validate and atomically accept the candidate, then queue it for online clients. |
| `/crmp import other.json` | Alias for `apply`; reads a server-local file from the preset directory. |
| `/crmp rollback` | Restore the immediately previous accepted content as a new, increasing revision. |
| `/crmp edit <rule_id> priority <integer>` | Change one rule's priority. |
| `/crmp edit <rule_id> enabled true` | Enable a rule; `false` disables it. |
| `/crmp edit <rule_id> silence true` | Make the rule deliberately silent while retaining its song pool for undo. |
| `/crmp edit <rule_id> force true` | Allow the rule to bypass minimum play time after the context settles. |
| `/crmp edit <rule_id> fade <ticks>` | Change that rule's fade duration. |
| `/crmp edit <rule_id> hold <ticks>` | Change that rule's minimum play duration. |
| `/crmp edit <rule_id> volume <number>` | Set the volume multiplier on every choice in that rule. |
| `/crmp volume <0..1>` | Change the preset's overall volume multiplier. |

Edits, validation, import and rollback require permission level 2. Rule IDs autocomplete. Player permissions and the same connected session are checked again immediately before an accepted edit is persisted. Console/RCON commands also pass the server permission check.

The initial command response says that work is queued. The later response reports either validation errors or the accepted revision and SHA-256. Disk access, parsing, DNS verification and persistence run on one bounded worker, with at most 32 pending operations. The server tick does not wait for this work.

## Live revisions and failure handling

A valid revision is persisted before it is announced. Each payload contains the complete rule snapshot and its digest, so a client never applies half an edit. Rule metadata is sent to one online player per tick to keep large player lists from causing a single update spike. New logins receive the current revision. A newer queued revision supersedes an obsolete queued payload.

Server acceptance and client playback readiness are separate states. A client may still be downloading or loading a new audio bundle. `/crmp status` shows `sent`, `staging`, `ready` or `failed`. A failed client keeps its previous playable revision; the server does not pretend that every player has finished applying an update. Apply and rollback both use the same client preparation path.

Invalid imports and edits leave the accepted state unchanged. The revision store retains the previous accepted content. If startup cannot load or authorize the saved preset, CRMP explicitly reports the error and serves the bundled fallback; it does not silently overwrite the saved files. A later valid apply can repair the configuration. A corrupt state that cannot be read safely remains an error and requires correcting that server-local JSON.

## New audio

Add an exact public hostname to `allowed-audio-hosts.json`, for example:

```json
{"allowedAudioHosts": ["music.example.org"]}
```

The policy is reread when a preset is validated or applied; no restart is needed. The preset's audio descriptor contains its HTTPS URL, SHA-256 and exact byte length. Wildcards, credentials, non-443 ports, private/local hosts and private/reserved DNS results are rejected. The server checks the descriptor and DNS on its worker; it never downloads audio. Clients never submit an audio URL to the server.

Only an authorized administrator can introduce a new descriptor through these commands. A client's status packet is a bounded diagnostic message and cannot change presets, filenames, policy or URLs. Downloads, cache verification, safe resource-pack preparation and client reload are handled by the client.

The shipped audio is original example audio. Names such as Route 111 and Rainbow Beach describe Anya's desired mappings; they do not grant redistribution rights to commercial tracks. Private replacement audio must be supplied separately.

