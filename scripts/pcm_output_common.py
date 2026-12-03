"""Pinned exact beta.5 identity for bounded mixed-output verification."""
from ui_playback_common import SOURCE, JAR_NAME, JAR_SHA, JAR_BYTES, candidate
from battle_case_common import ROOT, require, digest, read, write, safe_relative

BASE_RUN = '47017390550'
BASE_ARTIFACT = '15677682517'
BASE_HARNESS = 'fa72e4412606aea691182f53d765c18d2abbbf68'
CHECKPOINTS = ('ambient-output',)
EXPECTED_SOUND = 'crmp_local:pewter'
EXPECTED_HZ = 374
