#!/bin/bash
export ORTIX_PY=/usr/bin/python3 ORTIX_ST=$HOME/orca/workspaces/OrtixFile/ortix-file/prove PYTHONDONTWRITEBYTECODE=1 ORTIX_PROVE=$HOME/.cache/ortix-sw/prove
timeout -k 60 2300 python3 -u tools/ortix/prove/prova.py $1 ~/Coding/Gadgetbridge/app/build/outputs/apk/astro/release/AstroBridge-release.apk app/build/outputs/apk/astro/release/OrtixSmartwatch-release.apk "${@:2}" > ~/.cache/ortix-sw/$1.log 2>&1
