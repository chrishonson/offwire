import json

import pytest

torch = pytest.importorskip("torch")
st = pytest.importorskip("safetensors.torch")

import merge_adapter as m


def write_fixture(tmp_path, base_prefix="model.language_model", r=2, alpha=4):
    torch.manual_seed(0)
    base_dir, ad_dir = tmp_path / "base", tmp_path / "adapter"
    base_dir.mkdir()
    ad_dir.mkdir()
    q = torch.randn(6, 4).to(torch.bfloat16)
    other = torch.randn(3, 3).to(torch.bfloat16)
    st.save_file({f"{base_prefix}.layers.0.self_attn.q_proj.weight": q,
                  f"{base_prefix}.layers.0.other.weight": other,
                  "model.vision_tower.layers.0.self_attn.q_proj.weight": torch.randn(6, 4).to(torch.bfloat16)},
                 str(base_dir / "model.safetensors"))
    (base_dir / "config.json").write_text("{}")
    a, b = torch.randn(r, 4), torch.randn(6, r)
    st.save_file({"base_model.model.model.language_model.layers.0.self_attn.q_proj.lora_A.weight": a,
                  "base_model.model.model.language_model.layers.0.self_attn.q_proj.lora_B.weight": b},
                 str(ad_dir / "adapter_model.safetensors"))
    (ad_dir / "adapter_config.json").write_text(json.dumps({"r": r, "lora_alpha": alpha}))
    return base_dir, ad_dir, q, a, b, other, alpha / r


@pytest.mark.parametrize("prefix", ["model.language_model", "language_model"])
def test_merge_matches_formula(tmp_path, prefix):
    base_dir, ad_dir, q, a, b, other, scale = write_fixture(tmp_path, prefix)
    out = tmp_path / "merged"
    assert m.merge(str(base_dir), str(ad_dir), str(out)) == 1
    merged = st.load_file(str(out / "model.safetensors"))
    want = (q.float() + (b @ a) * scale).to(torch.bfloat16)
    assert torch.equal(merged[f"{prefix}.layers.0.self_attn.q_proj.weight"], want)
    assert torch.equal(merged[f"{prefix}.layers.0.other.weight"], other)
    assert merged["model.vision_tower.layers.0.self_attn.q_proj.weight"].dtype == torch.bfloat16
    assert (out / "config.json").exists()


def test_missing_base_tensor_is_an_error(tmp_path):
    base_dir, ad_dir, *_ = write_fixture(tmp_path)
    st.save_file({"model.language_model.layers.9.x.weight": torch.zeros(2, 2)}, str(base_dir / "model.safetensors"))
    with pytest.raises(KeyError):
        m.merge(str(base_dir), str(ad_dir), str(tmp_path / "merged"))


def test_rslora_and_dora():
    assert m.adapter_scale({"r": 16, "lora_alpha": 32}) == 2.0
    assert m.adapter_scale({"r": 16, "lora_alpha": 32, "use_rslora": True}) == 8.0
    with pytest.raises(ValueError):
        m.adapter_scale({"r": 16, "lora_alpha": 32, "use_dora": True})
