#!/bin/zsh
# Stock eval, LoRA training, tuned eval, report. Each step resumes where it stopped.
cd ~/models/offwire-qlora
PY=.venv/bin/python
echo "START $(date +%T)"
$PY code/offwire_lora_mps.py baseline || { echo "BASELINE FAILED"; exit 1; }
echo "BASELINE DONE $(date +%T)"
$PY code/offwire_lora_mps.py train || { echo "TRAIN FAILED"; exit 1; }
[ -f adapter/adapter_config.json ] || { echo "NO ADAPTER (training stopped early?)"; exit 1; }
echo "TRAIN DONE $(date +%T)"
$PY code/offwire_lora_mps.py tuned || { echo "TUNED FAILED"; exit 1; }
echo "ALL DONE $(date +%T)"
