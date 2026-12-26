#!/usr/bin/env bash
# Starts Claude Code as the user would from a terminal: their own sign-in, and none of the settings of a session this was called from.
cd "$(dirname "$0")/.."
clean=()
for v in $(env | grep -oE '^(CLAUDE|ANTHROPIC)[A-Z_]*'); do clean+=(-u "$v"); done
exec env "${clean[@]}" claude "$@"
