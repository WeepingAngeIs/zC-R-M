"""Unchanged packaged candidate and retained native-battle evidence."""
from battle_case_common import *

BASELINE_HARNESS = '142d02355cd80d1a96357b9a4128bb3571278a2e'
BASELINE_RUN = '46867473084'
BASELINE_ARTIFACT = '15596237044'
BASELINE_CAPTURES = 67
BASELINE_VISUAL_REVIEW = '7d6ee6fdb11336954848e5184d4764e3da784cfb'
HANDOFF_CHECKPOINTS = ('overworld-before', 'outbound-portal', 'nether-active', 'return-portal', 'overworld-return')

# A confirmed packaged beta.3 regression authorizes the narrow product fix.
# Its newly built identity is read only after the hosted archive audit.
import os
HANDOFF_FIX = os.environ.get('CRMP_HANDOFF_FIX') == 'true'
PRIOR_JAR_SHA, PRIOR_SOURCE = JAR_SHA, SOURCE
if HANDOFF_FIX:
    BASELINE_HARNESS = 'f4661cf574e11c902509c7dd5ef45e8878a7e3c5'
    BASELINE_RUN = '46934052356'
    BASELINE_ARTIFACT = '15637043034'
    BASELINE_CAPTURES = 70
    SOURCE = os.environ['GITHUB_SHA']
    JAR_NAME = 'cobblemon-reactive-music-presets-0.1.0-beta.4.jar'
    candidate_path = ROOT / 'build/ci/handoff-candidate.json'
    candidate = read(candidate_path) if candidate_path.exists() else {}
    JAR_SHA, JAR_BYTES = candidate.get('sha256', ''), candidate.get('bytes', 0)
