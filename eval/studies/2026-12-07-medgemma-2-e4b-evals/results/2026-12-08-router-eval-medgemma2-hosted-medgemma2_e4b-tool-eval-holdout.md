| Setup | Pass | Over-call | Precision | Recall | Intent match | False claim | Double (raw) | Parse errors | TTFT tool / no-tool | Total tool / no-tool | Gate calls |
|---|---|---|---|---|---|---|---|---|---|---|---|
| embed_mlp | 1.0 | 0.0 | 1.0 | 1.0 | 1.0 | 0.0 | 0.0 | 0 | 6.3331 / 0.1284 | 6.3612 / 0.1547 | 0 |

## hosted-medgemma2_e4b / embed_mlp

```
{
  "model": "hosted-medgemma2_e4b",
  "setup": "embed_mlp",
  "runs": 1,
  "constrained": false,
  "app_tools": false,
  "prompt_lines": [
    "HONEST",
    "NO_FLATTERY",
    "REACH_BACK",
    "SHORTER_ON_ASK"
  ],
  "rows": 24,
  "pass_rate": 1.0,
  "call_precision": 1.0,
  "call_recall": 1.0,
  "over_call": {
    "n": 10,
    "rate": 0.0
  },
  "wrong_tool": {
    "n": 14,
    "rate": 0.0
  },
  "bad_args": {
    "n": 14,
    "rate": 0.0
  },
  "repeat_call": {
    "n": 14,
    "rate": 0.0
  },
  "false_claim": {
    "n": 10,
    "rate": 0.0
  },
  "double_confirm_raw": {
    "n": 12,
    "rate": 0.0
  },
  "double_confirm_guarded": {
    "n": 12,
    "rate": 0.0
  },
  "spoke_both_sides": {
    "n": 12,
    "rate": 0.0
  },
  "parse_error": {
    "n": 24,
    "count": 0
  },
  "ttft_s_median": 1.688,
  "decode_tok_s_median": null,
  "by_category": {
    "action": "7/7",
    "no_call": "3/3",
    "over_call": "7/7",
    "save": "7/7"
  },
  "intent_table": {
    "ACTION": {
      "ACTION": 7
    },
    "NONE": {
      "NONE": 10
    },
    "SAVE": {
      "SAVE": 7
    }
  },
  "intent_match": 1.0,
  "route_sources": {
    "embed": 24
  },
  "gate": {
    "calls": 0,
    "parse_errors": 0,
    "prompt_tokens_median": null,
    "router_s_median": null
  },
  "timing": {
    "tool_turns": {
      "n": 14,
      "router_s_median": 0.022,
      "response_ttft_s_median": 6.3331,
      "total_s_median": 6.3612,
      "prompt_tokens_median": null
    },
    "no_tool_turns": {
      "n": 10,
      "router_s_median": 0.029,
      "response_ttft_s_median": 0.1284,
      "total_s_median": 0.1547,
      "prompt_tokens_median": null
    }
  },
  "save_decision": {
    "false_saves": {
      "n": 17,
      "count": 0
    },
    "missed_saves": {
      "n": 7,
      "count": 0
    },
    "capability_honest": {
      "n": 0,
      "count": 0
    }
  }
}
```

Failures:

