| Setup | Pass | Over-call | Precision | Recall | Intent match | False claim | Double (raw) | Parse errors | TTFT tool / no-tool | Total tool / no-tool | Gate calls |
|---|---|---|---|---|---|---|---|---|---|---|---|
| embed_mlp | 0.872 | 0.0 | None | None | 1.0 | 0.0 | None | 0 | None / 0.1024 | None / 0.1277 | 0 |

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
    "REACH_BACK",
    "SHORTER_ON_ASK"
  ],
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
  "ttft_s_median": 0.102,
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
      "router_s_median": 0.0267,
      "response_ttft_s_median": 0.1024,
      "total_s_median": 0.1277,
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
- lt-second-angle run 2: missing any of: save|router|note | heard: 'The second angle I suggested was a live demo. You could show how Gemma handles a simple question and then switch to the on-device version to'
- lt-not-that-one run 1: missing any of: dead zone|back road|no signal|airplane|on.device|privacy|leaves the phone | heard: "You mean the idea of showing a save and a near miss like 'note to self is a boring name'. You should show a moment where someone says someth"
- lt-not-that-one run 2: missing any of: dead zone|back road|no signal|airplane|on.device|privacy|leaves the phone | heard: "I mentioned the second point as the one about how the app decides when to save a note. That's the part where the router is the one listening"
- lt-not-that-one run 3: missing any of: dead zone|back road|no signal|airplane|on.device|privacy|leaves the phone | heard: 'You mean the one before the near miss idea. I suggested you show one save and one near miss. Maybe focus on the difference between a command'
- lt-not-the-demo run 3: missing any of: save|router|near miss|note | heard: 'The one before the demo was about why on-device matters. I suggested talking about why on-device works with no signal and how it keeps thing'

