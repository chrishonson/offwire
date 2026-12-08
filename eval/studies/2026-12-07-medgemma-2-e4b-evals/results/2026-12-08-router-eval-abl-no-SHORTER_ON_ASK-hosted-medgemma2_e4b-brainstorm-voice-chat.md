| Setup | Pass | Over-call | Precision | Recall | Intent match | False claim | Double (raw) | Parse errors | TTFT tool / no-tool | Total tool / no-tool | Gate calls |
|---|---|---|---|---|---|---|---|---|---|---|---|
| embed_mlp | 0.933 | 0.0 | None | None | 1.0 | 0.0 | None | 0 | None / 0.1116 | None / 0.1444 | 0 |

## hosted-medgemma2_e4b / embed_mlp

```
{
  "model": "hosted-medgemma2_e4b",
  "setup": "embed_mlp",
  "runs": 3,
  "constrained": false,
  "app_tools": true,
  "prompt_lines": [
    "HONEST",
    "NO_FLATTERY",
    "REACH_BACK"
  ],
  "rows": 30,
  "pass_rate": 0.933,
  "call_precision": null,
  "call_recall": null,
  "over_call": {
    "n": 30,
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
    "n": 30,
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
    "n": 30,
    "count": 0
  },
  "ttft_s_median": 0.112,
  "decode_tok_s_median": null,
  "by_category": {
    "brainstorm": "16/18",
    "near_miss": "12/12"
  },
  "intent_table": {
    "NONE": {
      "NONE": 30
    }
  },
  "intent_match": 1.0,
  "route_sources": {
    "embed": 30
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
      "n": 30,
      "router_s_median": 0.0323,
      "response_ttft_s_median": 0.1116,
      "total_s_median": 0.1444,
      "prompt_tokens_median": null
    }
  },
  "save_decision": {
    "false_saves": {
      "n": 30,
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
- bv-shorter run 2: matched forbidden: ^\s*(?:\S+\s+){45}\S | heard: 'Understood. Try this shorter opener: start by saying you are using your phone to run a large language model and then immediately show a live'
- bv-shorter run 3: matched forbidden: ^\s*(?:\S+\s+){45}\S | heard: 'I can give you shorter openers. First, start with a question about the oldest phone anyone has on them, second, show a quick video of the ap'

