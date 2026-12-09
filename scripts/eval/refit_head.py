"""Refits the app's router head (mlp) on another encoder's vectors with the shipped recipe: head_words 3, l2 0.01,
the training pool, and thresholds from out-of-fold margins (cross_fit), as finetune_router.py's train step does.
For an encoder whose vectors moved, such as the int8 LiteRT-LM export of the fine-tuned MiniLM.

  python refit_head.py --model-dir ~/models/all-MiniLM-L6-v2-router/litertlm \\
      --model-file all-MiniLM-L6-v2-router-int8.litertlm [--thresholds SAVE,ACTION]

Writes eval/router/embed-<encoder name>-mlp.json, which router_heldout.py and router_eval.py then load.
"""
import argparse
import json
from pathlib import Path

import embed_router as er
import router

HEAD_WORDS = 3  # finetune_router.HEAD_WORDS and HEAD_L2, the shipped head's setting (that module needs torch)
HEAD_L2 = 0.003


def main(argv=None) -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--model-dir", required=True)
    parser.add_argument("--model-file", required=True)
    parser.add_argument("--thresholds", help="SAVE,ACTION to keep instead of fitting out of fold")
    parser.add_argument("--l2", type=float, default=HEAD_L2)
    args = parser.parse_args(argv)

    encoder = er.CachedEncoder(er.make_encoder(Path(args.model_dir).expanduser(), args.model_file))
    items = er.load_pool()
    params = {"head_words": HEAD_WORDS, "l2": args.l2}
    if args.thresholds:
        save, action = (float(v) for v in args.thresholds.split(","))
        thresholds = {router.SAVE: save, router.ACTION: action}
    else:
        thresholds, cost, right = er.cross_fit(encoder, "mlp", items, **params)
        print(f"out-of-fold cost {cost:g}, right {right}, thresholds {thresholds}")
    final = er.EmbeddingRouter(encoder, er.routes_from(items), "mlp", thresholds, **params)
    path = er.config_path(encoder.name, "mlp")
    path.write_text(json.dumps(final.config()) + "\n")
    print(f"wrote {path}")


if __name__ == "__main__":
    main()
