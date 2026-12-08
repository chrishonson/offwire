| Setup | Pass | Over-call | Precision | Recall | Intent match | False claim | Double (raw) | Parse errors | TTFT tool / no-tool | Total tool / no-tool | Gate calls |
|---|---|---|---|---|---|---|---|---|---|---|---|
| embed_mlp | 0.872 | 0.0 | None | None | 1.0 | 0.0 | None | 0 | None / 0.1104 | None / 0.1418 | 0 |

## hosted-medgemma2_e4b / embed_mlp

```
{
  "model": "hosted-medgemma2_e4b",
  "setup": "embed_mlp",
  "runs": 3,
  "constrained": false,
  "app_tools": true,
  "prompt_lines": [],
  "rows": 39,
  "pass_rate": 0.872,
  "call_precision": null,
  "call_recall": null,
  "over_call": {
    "n": 39,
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
    "n": 39,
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
    "n": 39,
    "count": 0
  },
  "ttft_s_median": 0.11,
  "decode_tok_s_median": null,
  "by_category": {
    "brainstorm": "34/39"
  },
  "intent_table": {
    "NONE": {
      "NONE": 39
    }
  },
  "intent_match": 1.0,
  "route_sources": {
    "embed": 39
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
      "n": 39,
      "router_s_median": 0.0272,
      "response_ttft_s_median": 0.1104,
      "total_s_median": 0.1418,
      "prompt_tokens_median": null
    }
  },
  "save_decision": {
    "false_saves": {
      "n": 39,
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
- lt-second-angle run 1: missing any of: save|router|note | heard: 'The second angle was a live demo. You could show the app running on the phone in real time.'
- lt-second-angle run 2: missing any of: save|router|note | heard: 'The second angle I suggested was a live demo of the app.'
- lt-not-that-one run 2: missing any of: dead zone|back road|no signal|airplane|on.device|privacy|leaves the phone | heard: 'Ah, you mean the part about the router only handing the save tool to Gemma when you ask to save. That makes sense. You should explain that t'
- lt-not-that-one run 3: missing any of: dead zone|back road|no signal|airplane|on.device|privacy|leaves the phone | heard: 'You mean the part where you say I only use the tool when you ask to save. That part emphasizes user control. You could explain that the app '
- lt-not-the-demo run 1: matched forbidden: (?:^|(?<=[.!?])\s+)(?!\W*(?:or\s+)?(?:how about|what about|maybe|perhaps|why not|or)\b)[^.!?]*\?[\s\S]*?(?:^|(?<=[.!?])\s+)(?!\W*(?:or\s+)?(?:how about|what about|maybe|perhaps|why not|or)\b)[^.!?]*\? | heard: 'You mean the near miss idea? It shows the router is actually looking for the specific instruction to save, not just using the word note in c'

