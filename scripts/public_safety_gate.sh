#!/bin/sh
set -eu
cd "$(git rev-parse --show-toplevel)"
export GIT_NO_REPLACE_OBJECTS=1
exec python3 -IB scripts/public_safety_gate.py "$@"
