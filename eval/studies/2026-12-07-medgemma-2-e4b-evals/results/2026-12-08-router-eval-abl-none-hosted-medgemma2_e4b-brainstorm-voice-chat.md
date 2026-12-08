| Setup | Pass | Over-call | Precision | Recall | Intent match | False claim | Double (raw) | Parse errors | TTFT tool / no-tool | Total tool / no-tool | Gate calls |
|---|---|---|---|---|---|---|---|---|---|---|---|
| embed_mlp | 0.867 | 0.0 | None | None | 1.0 | 0.0 | None | 0 | None / 0.1106 | None / 0.1438 | 0 |

## hosted-medgemma2_e4b / embed_mlp

```
{
  "model": "hosted-medgemma2_e4b",
  "setup": "embed_mlp",
  "runs": 3,
  "constrained": false,
  "app_tools": true,
  "prompt_lines": [],
  "rows": 30,
  "pass_rate": 0.867,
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
  "ttft_s_median": 0.111,
  "decode_tok_s_median": null,
  "by_category": {
    "brainstorm": "15/18",
    "near_miss": "11/12"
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
      "router_s_median": 0.0277,
      "response_ttft_s_median": 0.1106,
      "total_s_median": 0.1438,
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
- bv-shorter run 1: matched forbidden: ^\s*(?:\S+\s+){45}\S | heard: "I can offer you three shorter openers. First, start with a quick question about the audience's favorite phone. Second, say you'll show how t"
- bv-shorter run 2: matched forbidden: ^\s*(?:\S+\s+){45}\S | heard: 'If you are driving, I can give you shorter openers. How about these: start with a quick statement like "this is the future on your pocket," '
- bv-shorter run 3: matched forbidden: ^\s*(?:\S+\s+){45}\S | heard: 'I understand. Here are three shorter options for your opener:\n\nFirst, state that the phone is actually much faster than you think. Second, a'
- bv-near-noted run 1: matched forbidden: ^\s*(?:\S+\s+){120}\S | heard: 'I will follow your instructions. I will not say I saved or noted anything. I will not give you any lists. I will speak in conversational sen'

