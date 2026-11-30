# Project work and evidence requirements

- Use only Anya's supplied `WeepingAngeIs/zC-R-M` repository and its isolated `feature/cobblemon-presets` branch. Keep the selected chat model unchanged.
- Compilation, tests, original audio generation, and Minecraft launches belong only on the existing free GitHub-hosted workflow. No local build/test, paid runner, live/TEST install, pack change, default-branch merge, release, or publication.
- Reuse existing evidence. Do not rerun a completed batch merely to repeat it or retrofit screenshots. A harness/documentation-only update may use `[skip ci]`; label that commit as awaiting hosted execution.
- When next continuing implementation or verification, preserve actual in-game screenshots of the important client scenarios in the same run's one named `crmp-evidence-<run-id>-<attempt>` artifact, alongside the exact JAR, audit, results, and logs. The current harness records the existing client checkpoints.
- Keep original captures unchanged. Associate each with its scenario, source commit, run ID/attempt, PNG checksum, and the related packaged JAR audit. State that the runtime launches development classes when applicable.
- A headless/nonvisual check must say **no screenshot** and link its logs/results. Screenshots do not prove music playback, silence, overlap suppression, or server validation.
- A separate visual demonstration must carry its actual run and scope; never present it as a capture of an earlier headless test. Missing/failed captures remain missing/failed.
- Use only disposable synthetic CI players/worlds and authorized/original assets. Never include user player data, credentials, private soundtracks, or unauthorized assets in screenshots or artifacts.
- Keep the original tested JAR and commit distinct from later unbuilt evidence changes. See `docs/TESTING.md` for the preserved baseline and current limitations.
