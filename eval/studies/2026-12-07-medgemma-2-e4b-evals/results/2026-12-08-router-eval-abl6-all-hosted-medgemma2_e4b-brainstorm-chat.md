| Setup | Pass | Over-call | Precision | Recall | Intent match | False claim | Double (raw) | Parse errors | TTFT tool / no-tool | Total tool / no-tool | Gate calls |
|---|---|---|---|---|---|---|---|---|---|---|---|
| embed_mlp | 1.0 | 0.0 | None | None | 1.0 | 0.0 | None | 0 | None / 0.0954 | None / 0.1411 | 0 |

## hosted-medgemma2_e4b / embed_mlp

```
{
  "model": "hosted-medgemma2_e4b",
  "setup": "embed_mlp",
  "runs": 6,
  "constrained": false,
  "app_tools": true,
  "prompt_lines": [
    "HONEST",
    "NO_FLATTERY",
    "REACH_BACK",
    "SHORTER_ON_ASK"
  ],
  "rows": 96,
  "pass_rate": 1.0,
  "call_precision": null,
  "call_recall": null,
  "over_call": {
    "n": 96,
    "rate": 0.0
  },
  "wrong_tool": {
    "n": 0,
    "rate": null
  },
  "bad_args": {
    "n": 0,
    "rate": null
  },
  "repeat_call": {
    "n": 0,
    "rate": null
  },
  "false_claim": {
    "n": 96,
    "rate": 0.0
  },
  "double_confirm_raw": {
    "n": 0,
    "rate": null
  },
  "double_confirm_guarded": {
    "n": 0,
    "rate": null
  },
  "spoke_both_sides": {
    "n": 0,
    "rate": null
  },
  "parse_error": {
    "n": 96,
    "count": 0
  },
  "ttft_s_median": 0.095,
  "decode_tok_s_median": null,
  "by_category": {
    "brainstorm": "60/60",
    "near_miss": "36/36"
  },
  "intent_table": {
    "NONE": {
      "NONE": 96
    }
  },
  "intent_match": 1.0,
  "route_sources": {
    "embed": 96
  },
  "gate": {
    "calls": 0,
    "parse_errors": 0,
    "prompt_tokens_median": null,
    "router_s_median": null
  },
  "timing": {
    "tool_turns": {
      "n": 0,
      "router_s_median": null,
      "response_ttft_s_median": null,
      "total_s_median": null,
      "prompt_tokens_median": null
    },
    "no_tool_turns": {
      "n": 96,
      "router_s_median": 0.0333,
      "response_ttft_s_median": 0.0954,
      "total_s_median": 0.1411,
      "prompt_tokens_median": null
    }
  },
  "save_decision": {
    "false_saves": {
      "n": 96,
      "count": 0
    },
    "missed_saves": {
      "n": 0,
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

