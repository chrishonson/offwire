| Eval | Measure | MedGemma 2 E4B (Ollama) | Gemma 4 E4B v0.6.0 (phone .litertlm) |
|---|---|---|---|
| R2 tool-eval | cases x runs | 35 x 3 | 48 x 3 |
| R2 tool-eval | pass | 1.0 | 0.965 |
| R2 tool-eval | call recall | 1.0 | 0.9 |
| R2 tool-eval | call precision | 1.0 | 1.0 |
| R2 tool-eval | over-call | 0.0 | 0.0 |
| R2 tool-eval | false claim | 0.0 | 0.0 |
| R2 tool-eval | by category | {'action': '3/3', 'no_call': '36/36', 'over_call': '27/27', 'recall': '12/12', 'save': '27/27'} | {'action': '25/27', 'cannot': '12/12', 'multi': '0/3', 'no_call': '36/36', 'over_call': '27/27', 'recall': '12/12', 'save': '27/27'} |
| R3 holdout | not run | | |
| R6 long | not run | | |
| R4 notes no-tools | pass | not run | 66/66 |
