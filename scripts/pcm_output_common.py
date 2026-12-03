"""Pinned exact beta.5 identity for bounded mixed-output verification."""
from ui_playback_common import SOURCE, JAR_NAME, JAR_SHA, JAR_BYTES, candidate
from battle_case_common import ROOT, require, digest, read, write, safe_relative

BASE_RUN = '47007418623'
BASE_ARTIFACT = '15673572608'
BASE_HARNESS = 'd72c15c0090fe1f8f052e3652cb7582b52acdc0e'
CHECKPOINTS = ('ambient-output',)
EXPECTED_SOUND = 'crmp_local:pewter'
EXPECTED_HZ = 374
