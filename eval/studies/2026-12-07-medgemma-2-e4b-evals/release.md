| Eval | Measure | MedGemma 2 E4B (Ollama) | Gemma 4 E4B v0.6.0 (phone .litertlm) |
|---|---|---|---|
| R2 tool-eval | cases, rows | 48, 118 | 48, 144 |
| R2 tool-eval | pass | 1.0 | 0.965 |
| R2 tool-eval | call recall | 1.0 | 0.9 |
| R2 tool-eval | call precision | 1.0 | 1.0 |
| R2 tool-eval | over-call | 0.0 | 0.0 |
| R2 tool-eval | false claim | 0.0 | 0.0 |
| R2 tool-eval | by category | {'action': '11/11', 'cannot': '4/4', 'multi': '1/1', 'no_call': '36/36', 'over_call': '27/27', 'recall': '12/12', 'save': '27/27'} | {'action': '25/27', 'cannot': '12/12', 'multi': '0/3', 'no_call': '36/36', 'over_call': '27/27', 'recall': '12/12', 'save': '27/27'} |
| R3 holdout | cases, rows | 24, 24 | 24, 72 |
| R3 holdout | pass | 1.0 | 0.903 |
| R3 holdout | call recall | 1.0 | 1.0 |
| R3 holdout | call precision | 1.0 | 0.875 |
| R3 holdout | over-call | 0.0 | 0.2 |
| R3 holdout | false claim | 0.0 | 0.0 |
| R3 holdout | by category | {'action': '7/7', 'no_call': '3/3', 'over_call': '7/7', 'save': '7/7'} | {'action': '21/21', 'no_call': '9/9', 'over_call': '15/21', 'save': '20/21'} |
| R6 long | pass | not run | 0.752 (105 cases x 1) |
| R4 notes no-tools | pass | 66/66 | 66/66 |
