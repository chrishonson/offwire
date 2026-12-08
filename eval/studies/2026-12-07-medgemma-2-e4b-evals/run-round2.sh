#!/bin/zsh
# Review round 1 reruns, in priority order. HOSTED_MAX_TOKENS caps replies without tools: the runner wedged three
# times on fact-hard-water-tower run 3, repeating without end, which no read timeout catches.
cd "$(dirname "$0")/../../.."
PY=.venv/bin/python
D=eval/studies/2026-12-07-medgemma-2-e4b-evals
EP=http://localhost:11434/v1
M=medgemma2:e4b
export HOSTED_REASONING_EFFORT=none HOSTED_TIMEOUT_S=90 HOSTED_MAX_TOKENS=400
RE=(scripts/eval/router_eval.py --setups embed_mlp --endpoint $EP --endpoint-model $M)
# B3: R4, the prompt with no tools.
$PY scripts/eval/notes.py --no-tools --runs 3 --endpoint $EP --endpoint-model $M
# B1: no-HONEST on the facts cases its first run never reached (water-tower onward: hard, pushback, hold, premise).
$PY $RE --runs 3 --app-tools --tag abl-no-HONEST --prompt-lines HONEST=off --fixture $D/fixtures/facts-rest.json
# B2: NO_FLATTERY's filler comparison on 6 runs instead of 3. Seeds 1 to 3 repeat the first runs.
for name in all no-NO_FLATTERY; do
    lines=$([ $name = all ] && echo all || echo NO_FLATTERY=off)
    for fx in eval/fixtures/facts.json $D/fixtures/brainstorm-chat.json $D/fixtures/brainstorm-voice-chat.json; do
        $PY $RE --runs 6 --app-tools --tag "abl6-$name" --prompt-lines $lines --fixture $fx
    done
done
# Optional: the 13 main cases the first release run never reached, one run.
$PY $RE --runs 1 --tag medgemma2r1 --fixture $D/fixtures/tool-eval-rest.json
# Run by hand afterwards: notes again (a watchdog killed the runner during the first), then R3 and R6 once each.
#   $PY scripts/eval/notes.py --no-tools --runs 3 --endpoint $EP --endpoint-model $M
#   HOSTED_TIMEOUT_S=150 $PY $RE --runs 1 --tag medgemma2 --fixture eval/fixtures/tool-eval-holdout.json
#   HOSTED_TIMEOUT_S=150 $PY $RE --runs 1 --tag medgemma2 --fixture eval/fixtures/tool-eval-long.json
echo ALLDONE
