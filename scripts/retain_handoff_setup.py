"""Preserve the initial setup-only RCON reply mistake; no client test occurred."""
import os
import shutil
from handoff_common import *

require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('CRMP_HANDOFF_ONLY') == 'true', 'Hosted evidence only')
INPUT = ROOT / 'build/reuse/handoff-setup-diagnostic'
OUT = ROOT / 'build/ci/reused-setup-46933750622'
prior = read(INPUT / 'build/ci/handoff/runtime-result.json')
require(prior.get('success') is False and prior.get('run_id') == '46933750622'
        and prior.get('harness_commit') == '8710e866883b95e7345d9834d24b6fe5b61d0d82'
        and prior.get('jar_sha256') == JAR_SHA and prior.get('source_commit') == SOURCE
        and prior.get('error') == 'Normal fire did not activate the obsidian portal', 'Wrong incomplete setup diagnostic')
require(not list((INPUT / 'build/ci/handoff').rglob('*.png')), 'Setup-only run unexpectedly reached visual client checks')
require(not OUT.exists(), 'Refusing to overwrite original setup diagnostic')
files = []
for path in sorted((INPUT / 'build/ci/handoff').rglob('*')):
    if not path.is_file():
        continue
    require(path.suffix.lower() in {'.json', '.jsonl', '.log'}, 'Unexpected setup diagnostic payload')
    relative = path.relative_to(INPUT)
    target = OUT / relative
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(path, target)
    require(digest(target) == digest(path), 'Original diagnostic bytes changed')
    files.append({'path': str(target.relative_to(ROOT)), 'sha256': digest(target), 'bytes': target.stat().st_size})
write(OUT / 'retention.json', {
    'original_run': '46933750622', 'original_harness_commit': prior['harness_commit'],
    'source_commit': SOURCE, 'jar_sha256': JAR_SHA, 'files': files, 'screenshot': None,
    'scope': 'Probe compilation and exact server startup passed; fixture preparation incorrectly required /say output in RCON. The server log proves the portal activated. No client launch or dimension handoff was reached; no screenshot.',
})
