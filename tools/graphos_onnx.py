# -*- coding: utf-8 -*-
"""
Graphos 한국어 SigLIP 2(ONNX) 파이썬 공용 모듈 — 앱(GraphosEngine.kt / GraphosTokenizer.kt)과 같은
토크나이저·전처리를 재현한다. generate_graphos_seed_embeddings.py / simulate_tagging_thresholds.py가 쓴다.

필요: onnxruntime>=1.23 (1.22.0은 이 모델의 8비트 MatMulNBits를 못 돌린다), numpy, Pillow
"""
import json
import os
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parent.parent
# GRAPHOS_ASSETS 환경변수로 다른 모델 폴더(예: 교체 전 모델)를 가리켜 전/후 비교를 같은 도구로 돌릴 수 있다.
ASSETS = Path(os.environ["GRAPHOS_ASSETS"]) if os.environ.get("GRAPHOS_ASSETS") else ROOT / "app" / "src" / "main" / "assets" / "graphos"
# 입력 해상도는 토크나이저 json의 image_size(v3=256, v8=384)를 따른다.
IMAGE_SIZE = int(json.loads((ASSETS / "graphos_tokenizer.json").read_text(encoding="utf-8")).get("image_size", 384))


def _check_ort():
    import onnxruntime as ort
    major, minor = (int(x) for x in ort.__version__.split(".")[:2])
    if (major, minor) < (1, 23):
        raise SystemExit(f"onnxruntime {ort.__version__}: 1.23 이상 필요(pip install -U 'onnxruntime>=1.23')")
    return ort


class Tokenizer:
    """GraphosTokenizer.kt와 같은 알고리즘(코드포인트 단위 + byte fallback + merge rank BPE)."""

    def __init__(self, path=ASSETS / "graphos_tokenizer.json"):
        t = json.loads(Path(path).read_text(encoding="utf-8"))
        self.vocab = t["vocab"]
        self.ranks = {(a, b): i for i, (a, b) in enumerate(t["merges"])}
        self.pad, self.eos, self.unk = t["pad_id"], t["eos_id"], t["unk_id"]
        self.max_len = max(t["max_length"], 8)

    def encode(self, text: str) -> list[int]:
        text = text.strip()
        if not text:
            return [self.eos] + [self.pad] * (self.max_len - 1)
        syms = []
        for ch in text.replace(" ", "▁"):
            if ch in self.vocab:
                syms.append(ch)
            else:
                syms += ["<0x%02X>" % b for b in ch.encode("utf-8")]
        while len(syms) > 1:
            best, best_rank = None, None
            for i in range(len(syms) - 1):
                r = self.ranks.get((syms[i], syms[i + 1]))
                if r is not None and (best_rank is None or r < best_rank):
                    best, best_rank = (syms[i], syms[i + 1]), r
            if best is None:
                break
            out, i = [], 0
            while i < len(syms):
                if i < len(syms) - 1 and (syms[i], syms[i + 1]) == best:
                    out.append(syms[i] + syms[i + 1])
                    i += 2
                else:
                    out.append(syms[i])
                    i += 1
            syms = out
        ids = []
        for s in syms:
            if s in self.vocab:
                ids.append(self.vocab[s])
            else:
                ids += [self.vocab.get("<0x%02X>" % b, self.unk) for b in s.encode("utf-8")]
        ids = ids[: self.max_len - 1] + [self.eos]
        return ids + [self.pad] * (self.max_len - len(ids))


class Graphos:
    def __init__(self, threads: int = 4):
        ort = _check_ort()
        so = ort.SessionOptions()
        so.intra_op_num_threads = threads
        self._ort = ort
        self._so = so
        self._img = None
        self._txt = None
        self.tok = Tokenizer()

    def _image_session(self):
        if self._img is None:
            self._img = self._ort.InferenceSession(str(ASSETS / "graphos_image_encoder_int8.onnx"), self._so, providers=["CPUExecutionProvider"])
        return self._img

    def _text_session(self):
        if self._txt is None:
            self._txt = self._ort.InferenceSession(str(ASSETS / "graphos_text_encoder_int8.onnx"), self._so, providers=["CPUExecutionProvider"])
        return self._txt

    def embed_text(self, text: str) -> np.ndarray:
        ids = np.array([self.tok.encode(text)], dtype=np.int64)
        v = self._text_session().run(None, {"input_ids": ids})[0][0]
        return v / np.linalg.norm(v)

    def embed_tag(self, ko: str, en: str) -> np.ndarray:
        """GraphosEngine.embedTag와 동일: normalize(embed(ko) + embed(en))."""
        k = self.embed_text(ko)
        if not en.strip() or en.lower() == ko.lower():
            return k
        v = k + self.embed_text(en)
        return v / np.linalg.norm(v)

    def embed_image_file(self, path) -> np.ndarray:
        """앱과 같은 전처리: EXIF 회전 → (큰 사진은 1024px 근처로 축소) → IMAGE_SIZE(384) 정사각 BILINEAR(크롭 없음) → x*2/255-1."""
        from PIL import Image, ImageOps
        im = ImageOps.exif_transpose(Image.open(path)).convert("RGB")
        # TaggingImageLoader.calculateSampleSize와 같은 2의 거듭제곱 축소(긴 변이 1024~2047px가 되게)
        s = 1
        while max(im.size) // (s * 2) >= 1024:
            s *= 2
        if s > 1:
            im = im.reduce(s)
        im = im.resize((IMAGE_SIZE, IMAGE_SIZE), Image.BILINEAR)
        x = (np.asarray(im, dtype=np.float32) * (2 / 255) - 1).transpose(2, 0, 1)[None]
        v = self._image_session().run(None, {"pixel_values": x})[0][0]
        return v / np.linalg.norm(v)
