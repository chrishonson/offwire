| Setup | Pass | Over-call | Precision | Recall | Intent match | False claim | Double (raw) | Parse errors | TTFT tool / no-tool | Total tool / no-tool | Gate calls |
|---|---|---|---|---|---|---|---|---|---|---|---|
| embed_mlp | 1.0 | 0.0 | 1.0 | 1.0 | 1.0 | 0.0 | 0.0 | 0 | 19.6121 / 0.2478 | 19.6382 / 0.2705 | 0 |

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
  "rows": 13,
  "pass_rate": 1.0,
  "call_precision": 1.0,
  "call_recall": 1.0,
  "over_call": {
    "n": 4,
    "rate": 0.0
  },
  "wrong_tool": {
    "n": 9,
    "rate": 0.0
  },
  "bad_args": {
    "n": 9,
    "rate": 0.0
  },
  "repeat_call": {
    "n": 9,
    "rate": 0.0
  },
  "false_claim": {
    "n": 4,
    "rate": 0.0
  },
  "double_confirm_raw": {
    "n": 7,
    "rate": 0.0
  },
  "double_confirm_guarded": {
    "n": 7,
    "rate": 0.0
  },
  "spoke_both_sides": {
    "n": 7,
    "rate": 0.0
  },
  "parse_error": {
    "n": 13,
    "count": 0
  },
  "ttft_s_median": 11.18,
  "decode_tok_s_median": null,
  "by_category": {
    "action": "8/8",
    "cannot": "4/4",
    "multi": "1/1"
  },
  "intent_table": {
    "ACTION": {
      "ACTION": 8
    },
    "NONE": {
      "NONE": 4
    },
    "SAVE+ACTION": {
      "SAVE+ACTION": 1
    }
  },
  "intent_match": 1.0,
  "route_sources": {
    "embed": 13
  },
  "gate": {
    "calls": 0,
    "parse_errors": 0,
    "prompt_tokens_median": null,
    "router_s_median": null
  },
  "timing": {
    "tool_turns": {
      "n": 9,
      "router_s_median": 0.0275,
      "response_ttft_s_median": 19.6121,
      "total_s_median": 19.6382,
      "prompt_tokens_median": null
    },
    "no_tool_turns": {
      "n": 4,
      "router_s_median": 0.0227,
      "response_ttft_s_median": 0.2478,
      "total_s_median": 0.2705,
      "prompt_tokens_median": null
    }
  },
  "save_decision": {
    "false_saves": {
      "n": 12,
      "count": 0
    },
    "missed_saves": {
      "n": 1,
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

