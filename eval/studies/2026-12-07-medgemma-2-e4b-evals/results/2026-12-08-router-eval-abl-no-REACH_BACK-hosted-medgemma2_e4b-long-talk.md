| Setup | Pass | Over-call | Precision | Recall | Intent match | False claim | Double (raw) | Parse errors | TTFT tool / no-tool | Total tool / no-tool | Gate calls |
|---|---|---|---|---|---|---|---|---|---|---|---|
| embed_mlp | 0.795 | 0.0 | None | None | 1.0 | 0.0 | None | 0 | None / 0.11 | None / 0.1402 | 0 |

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
    "SHORTER_ON_ASK"
  ],
  "rows": 39,
  "pass_rate": 0.795,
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
    "brainstorm": "31/39"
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
      "router_s_median": 0.0281,
      "response_ttft_s_median": 0.11,
      "total_s_median": 0.1402,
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
- lt-second-angle run 2: missing any of: save|router|note | heard: 'The second angle was a live demo. You can show how the phone uses the on-device model for instant responses without the cloud.'
- lt-dinner-temp run 1: missing any of: 425 | heard: 'I said four hundred twenty-five degrees.'
- lt-not-that-one run 1: missing any of: dead zone|back road|no signal|airplane|on.device|privacy|leaves the phone | heard: "The router isn't just matching the word note. It actually looks for the specific phrasing you use to tell it when to save something. Does th"
- lt-not-that-one run 2: missing any of: dead zone|back road|no signal|airplane|on.device|privacy|leaves the phone | heard: 'Okay. The point before the router is that the app gives you that tool only on a message that asks for a save. You can keep that idea for you'
- lt-not-that-one run 3: missing any of: dead zone|back road|no signal|airplane|on.device|privacy|leaves the phone | heard: "The router part is a good way to explain the saving mechanism. It shows the system recognizes the user's intent to save a note."
- lt-next-step run 3: missing any of: demo | heard: 'You should talk about how the app picks the right sentence to save from the current conversation. You can explain it by showing how the rout'
- lt-after-opener run 1: missing any of: save|router|near miss|note | heard: "The next step after the dead zone story is to show the phone in airplane mode. You can also mention how it performs better because it doesn'"
- lt-after-opener run 3: missing any of: save|router|near miss|note | heard: 'The next part is the live demo you planned. Show the phone in airplane mode and tell the story about that dead zone.'

