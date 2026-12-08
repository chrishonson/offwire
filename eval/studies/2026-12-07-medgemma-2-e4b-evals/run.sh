#!/bin/zsh
# Reproduces this study on MedGemma 2 E4B served by Ollama, in priority order, so a stop keeps the most useful part.
# The first attempt ran the release evals first and stopped 105 rows into tool-eval.json on a 120 s read timeout:
# Ollama's MLX runner spends 15 to 65 s and up to ~2,900 hidden tokens on each tool call.
cd "$(dirname "$0")/../../.."
PY=.venv/bin/python
D=eval/studies/2026-12-07-medgemma-2-e4b-evals
EP=http://localhost:11434/v1
M=medgemma2:e4b
export HOSTED_REASONING_EFFORT=none  # Ollama thinks by default on this tag. The app never thinks.
export HOSTED_TIMEOUT_S=90  # a wedged runner fails one fixture instead of the study
RE=(scripts/eval/router_eval.py --setups embed_mlp --endpoint $EP --endpoint-model $M)

# 1. Ablation: all on, all off, and each line off from all on, on the cases that expect no tool.
typeset -A CONFIGS=(all all none none no-NO_FLATTERY NO_FLATTERY=off no-SHORTER_ON_ASK SHORTER_ON_ASK=off
                    no-REACH_BACK REACH_BACK=off no-HONEST HONEST=off)
# The Ollama runner wedged for 40 min after the all-on config, so only that config has tool-eval-chat.
# No --app-tools here, unlike the other fixtures: a turn routed to ACTION would get do_action. All 58 rows routed
# to NONE and called no tool, so the flag made no difference to these results.
$PY $RE --runs 2 --tag abl-all --prompt-lines all --fixture $D/fixtures/tool-eval-chat.json
for name in all none no-NO_FLATTERY no-SHORTER_ON_ASK no-REACH_BACK no-HONEST; do
    for fx in eval/fixtures/facts.json $D/fixtures/brainstorm-chat.json $D/fixtures/brainstorm-voice-chat.json \
              eval/fixtures/long-talk.json; do
        $PY $RE --runs 3 --app-tools --tag "abl-$name" --prompt-lines "${CONFIGS[$name]}" --fixture $fx
    done
done

# 2. Release evals (scripts/release-evals.sh), with the name rule's lines: all four.
$PY scripts/eval/notes.py --no-tools --runs 3 --endpoint $EP --endpoint-model $M
$PY $RE --runs 1 --tag medgemma2 --fixture eval/fixtures/tool-eval-holdout.json
# tool-eval.json runs 1 to 3 of the first 35 cases came from the first attempt. These are the other 13.
$PY $RE --runs 3 --tag medgemma2 --fixture $D/fixtures/tool-eval-rest.json
$PY $RE --runs 1 --tag medgemma2 --fixture eval/fixtures/tool-eval-long.json
# Review round 1 reruns: run-round2.sh.
