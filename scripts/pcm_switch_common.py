"""Exact unchanged beta.5 and approved native PCM switch continuation."""
from ui_playback_common import SOURCE, JAR_NAME, JAR_SHA, JAR_BYTES, candidate
from battle_case_common import ROOT, require, digest, read, write, safe_relative
BASE_RUN = '47018236449'
BASE_ARTIFACT = '15678635103'
BASE_HARNESS = '83ad2b32fdec3b0a4e01887bd2e61e8633cc1cc6'
CHECKPOINTS = ('before-switch', 'switch-control', 'after-switch')
BEFORE_SOUND, AFTER_SOUND = 'crmp_local:pewter', 'crmp_ci:alternate'
BEFORE_HZ, AFTER_HZ = 374, 880
PRIOR_PCM_SHA = 'f6ed6fb2268db17cf566ac49524db3887461a7c657fd26060f9e2abad8e2e84c'
