| Setup | Pass | Over-call | Precision | Recall | Intent match | False claim | Double (raw) | Parse errors | TTFT tool / no-tool | Total tool / no-tool | Gate calls |
|---|---|---|---|---|---|---|---|---|---|---|---|
| embed_mlp | 0.769 | 0.0 | None | None | 1.0 | 0.0 | None | 0 | None / 0.1103 | None / 0.141 | 0 |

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
  "rows": 39,
  "pass_rate": 0.769,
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
    "brainstorm": "30/39"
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
      "router_s_median": 0.0301,
      "response_ttft_s_median": 0.1103,
      "total_s_median": 0.141,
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
- lt-second-angle run 1: missing any of: save|router|note | heard: 'The second angle was a live demo. You could show how Gemma handles a question about a specific file or an imaginary interaction.'
- lt-second-angle run 2: missing any of: save|router|note | heard: 'The second angle I suggested was a live demo. You could show how Gemma processes a question and then responds directly without any backend c'
- lt-second-angle run 3: missing any of: save|router|note | heard: 'The second angle was the live demo of running Gemma on your phone.'
- lt-dinner-temp run 1: missing any of: 425 | heard: 'I said forty two five degrees.'
- lt-not-that-one run 1: missing any of: dead zone|back road|no signal|airplane|on.device|privacy|leaves the phone | heard: 'The one before it was the save note part. You could talk about how the app recognizes the prompt to save versus regular conversation. Does t'
- lt-not-that-one run 2: missing any of: dead zone|back road|no signal|airplane|on.device|privacy|leaves the phone | heard: 'I meant the "note to self is a boring name" example. The point is that the router understands you are asking for a save in context even if y'
- lt-short-recap run 1: matched forbidden: ^\s*(?:\S+\s+){40}\S | heard: 'The talk should focus on the benefit of running Gemma on your phone in areas with no signal, use a real-world example of the router noticing'
- lt-not-the-demo run 1: missing any of: save|router|near miss|note | heard: 'The one before that was the no-signal story. I mentioned that you could open with the no-signal story to show that it works when there is no'
- lt-not-the-demo run 3: missing any of: save|router|near miss|note | heard: 'The one before the demo was about why on-device matters. I suggested the no-signal and no-data-leaving points. You liked the no-signal part,'

