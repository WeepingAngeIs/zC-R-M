"""Pinned unchanged beta.5 and original evidence for one disconnect/rejoin."""
from ui_playback_common import SOURCE, JAR_NAME, JAR_SHA, JAR_BYTES, candidate
from battle_case_common import ROOT, require, digest, read, write, safe_relative

BASE_RUN = '46951028324'
BASE_ARTIFACT = '15645086533'
BASE_HARNESS = '50a950e2e7c8d286d8892017e20dd374a4aaa06a'
INPUT_RUN = '46993537887'
INPUT_ARTIFACT = '15667026128'
INPUT_HARNESS = '10c87b50cdfc3cb30d00dcad6e8c2236166e2479'
CHECKPOINTS = ('before-disconnect', 'disconnect-control', 'disconnected', 'rejoin-control', 'after-rejoin')
