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

## Limits of those results

The automated client uses Mesa software rendering and OpenAL's null audio driver. It proves that the Minecraft sound engine accepts and runs the expected streaming voice and that the vanilla overlap probe is rejected. It is not a human listening test or a measurement of Anya's hardware.

Minimal hosted runtime tests do not contain the full Cobblemon Unyielding modpack. Cobblemon's recognizable battle music compatibility, FancyMenu interactions, dimension-specific heightmap/time quirks, shader behavior and listening balance need a separate authorized full-pack test. This work does not install or launch the user's pack.

Downloader tests use controlled transports for precise truncation, corruption, size and bandwidth failures. An actual administrator's future audio host, TLS service, bandwidth and permissions cannot be verified before that host and bundle are supplied. The artifact includes original audio and does not need an external host to work.

No CurseForge/Modrinth submission, release publication, default-branch merge or live installation is performed by this workflow.
