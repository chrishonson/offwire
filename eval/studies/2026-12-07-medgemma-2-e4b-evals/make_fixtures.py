"""Writes this study's fixture subsets into fixtures/.

<name>-chat.json: the cases that expect no tool. The four E4B-only lines change only the no-tool prompt (HONEST also
reaches tool prompts but targets facts), and Ollama's MLX runner spends 15 to 65 s on each tool call, so the ablation
skips tool turns. tool-eval-rest.json: the 13 main cases after act-timer-oven, where the first release run stopped.
"""
import json
import sys
from pathlib import Path

HERE = Path(__file__).parent
REPO = HERE.parents[2]
sys.path.insert(0, str(REPO / "scripts" / "eval"))
import router_eval as re_  # noqa: E402

FIX = REPO / "eval" / "fixtures"
out = HERE / "fixtures"
out.mkdir(exist_ok=True)
for name in ("brainstorm", "brainstorm-voice", "tool-eval"):
    cases = json.loads((FIX / f"{name}.json").read_text())
    chat = [c for c in cases if re_.expected_intent(c) == "NONE"]
    (out / f"{name}-chat.json").write_text(json.dumps(chat, indent=1) + "\n")
main = json.loads((FIX / "tool-eval.json").read_text())
ids = [c["id"] for c in main]
(out / "tool-eval-rest.json").write_text(json.dumps(main[ids.index("act-timer-oven") + 1:], indent=1) + "\n")
