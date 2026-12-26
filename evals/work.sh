#!/usr/bin/env bash
# Runs real agents for the evaluation, on the plan of whoever is signed in to Claude Code on this PC.
# When the plan's limit is reached it stops everything and does not wait for a new window. Run it again to carry on. It deletes nothing.
#   evals/work.sh read|argue|names CASE ...
# Never run two of these at once, and never test.sh meanwhile: both use the test copy.
set -uo pipefail
cd "$(dirname "$0")/.."
what=$1
shift
mkdir -p logs-test
log=logs-test/work-$what.log
jobs='*'
if [ "$what" = names ]; then jobs='analysis-[0-9a-f]*[0-9a-f]'; fi   # not the steps that follow
stop=$(mktemp)   # gets a line when the limit is reached
db=nyayaflow-test-db-1

waiting() {
  local n=0 d
  for d in jobs-test/"$1"/$jobs/; do
    if [ -f "$d/job.json" ] && [ ! -f "$d/answer.json" ]; then n=$((n + 1)); fi
  done
  echo "$n"
}

agents() {
  local out=logs-test/$what-$1.json tries=0
  while [ "$tries" -lt 3 ]; do
    bash evals/claude.sh -p "$2" --model sonnet --allowedTools "Read" "Write" "Glob" "Agent" "Skill" "Bash(sleep:*)" --output-format json > "$out" 2> "$out.err" < /dev/null
    sleep 8
    if [ "$(waiting "$1")" = 0 ]; then
      echo "$(date -u +%T) $1 done, cost figure $(grep -oE '"total_cost_usd":[0-9.]+' "$out" | tail -1 | cut -d: -f2)" >> "$log"
      return 0
    fi
    if grep -qiE "hit your|usage limit|limit reached" "$out" "$out.err"; then
      echo "$(date -u +%T) $1 plan limit reached, stopping" | tee -a "$log" >> "$stop"
      return 1
    else
      tries=$((tries + 1))
      echo "$(date -u +%T) $1 left $(waiting "$1") jobs, try $tries" >> "$log"
    fi
  done
  echo "$(date -u +%T) $1 GAVE UP" >> "$log"
  return 1
}

one() {
  case $what in
    read)
      if [ "$(waiting "$1")" != 0 ]; then agents "$1" "/run-case test $1"; fi
      OUT=${OUT:-evals/recorded} bash evals/record.sh "$1" $db > /dev/null ;;
    argue)
      if [ "$(waiting "$1")" = 0 ]; then echo "$1 has no waiting jobs" >> "$log"; return 1; fi
      agents "$1" "/run-case test $1" || return 1
      bash evals/record-arguments.sh "$1" $db >> "$log" 2>&1
      bash evals/record-claims.sh "$1" $db >> "$log" 2>&1 ;;
    names)
      agents "$1" "Folders named analysis-* under $(pwd -W)/jobs-test/$1 each hold one job. For each that has job.json but no answer.json, start one nyaya-counsel agent. Its whole message is: Job folder: <absolute path of the folder>. Do not open the job files yourself. Do not start any other job, even if new folders appear. Stop when that agent has finished." ;;
  esac
}

for c in "$@"; do
  while [ "$(jobs -rp | wc -l)" -ge "${AT_ONCE:-3}" ]; do sleep 3; done
  if [ -s "$stop" ]; then echo "$(date -u +%T) stopped before $c" >> "$log"; break; fi
  one "$c" &
  sleep 4
done
wait
echo "$(date -u +%T) finished $what" >> "$log"
