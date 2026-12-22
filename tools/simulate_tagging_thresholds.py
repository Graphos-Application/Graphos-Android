# -*- coding: utf-8 -*-
"""
태깅 임계값(절대 임계값 / 1위 대비 상대 마진 / 사진당 최대 개수)을 기기 없이 고르기 위한 시뮬레이터.
TagRepository.analyzePhotoBlocking과 같은 순서로 계산한다:
  CLIP 제로샷 후보(topMatchingTags) → YOLO 억제(suppressYoloCompetingClipTags) → YOLO 태그 병합
그리고 measure_tagging_accuracy.py와 같은 방식으로 recall/precision을 낸다.

YOLO 탐지는 기기에서 뽑아온 DB의 AI 태그 중 신뢰도 >= 0.4(YoloEngine.MIN_CONFIDENCE)이고 COCO 매핑 태그인
것으로 복원한다(CLIP 점수는 0.4에 못 미치므로 구분된다). 2026-12-15 SigLIP 2 교체 때 이 방법으로 기존
MobileCLIP 수치(recall 97.6%/precision 60.7%)를 DB 임베딩만으로 정확히 재현해 시뮬레이터를 검증했다.

사용법(사진은 adb pull /sdcard/Pictures 로 받아둔 폴더):
    python tools/simulate_tagging_thresholds.py --photos pics/ --db gallery_ai.db --media-ids media_ids.txt
    python tools/simulate_tagging_thresholds.py ... --compare-prompts     # 태그 프롬프트 방식 비교
"""
import argparse
import json
import re
import sqlite3
import sys
from pathlib import Path

import numpy as np

from graphos_onnx import ASSETS, ROOT, Graphos

AUTO_TAG_EXCLUDED_EN = {"fun", "leisure", "standing", "cool", "indoor", "outdoor"}  # TagRepository와 동일
YOLO_MIN_CONFIDENCE = 0.4


def coco_tag_names() -> set[str]:
    src = (ROOT / "app/src/main/java/com/example/galleryai1/YoloEngine.kt").read_text(encoding="utf-8")
    block = src[src.index("val COCO_TO_TAG_EN"):]
    block = block[: block.index("\n)")]
    return set(re.findall(r'"[^"]+" to "([^"]+)"', block))


def simulate(sim, names, tag_en, tag_ko, gt, yolo, coco, thr, margin, topk, verbose=False):
    hit = req = tp = pred = 0
    for i, n in enumerate(names):
        s = sim[i]
        idx = [j for j in np.argsort(-s) if s[j] >= thr]
        if idx:
            best = s[idx[0]]
            idx = [j for j in idx if s[j] >= best - margin][:topk]
        clip = {tag_en[j] for j in idx}
        y = yolo.get(n, set())
        if y:
            clip = {e for e in clip if e not in coco or e in y}
        predicted = {tag_ko[e] for e in clip | y if e in tag_ko}
        required = set(gt[n].get("required", []))
        accepted = required | set(gt[n].get("accepted", []))
        hit += len(required & predicted); req += len(required)
        tp += len(predicted & accepted); pred += len(predicted)
        if verbose and (required - predicted or predicted - accepted):
            print(f"   {n}: 놓침 {sorted(required - predicted)} 오탐 {sorted(predicted - accepted)}")
    r = hit / req if req else 0
    p = tp / pred if pred else 0
    return r, p, (2 * p * r / (p + r) if p + r else 0)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--photos", required=True)
    ap.add_argument("--db", required=True, help="YOLO 탐지 복원용(어느 모델로 분석된 DB든 상관없음)")
    ap.add_argument("--media-ids", required=True)
    ap.add_argument("--ground-truth", default=str(Path(__file__).parent / "ground_truth.json"))
    ap.add_argument("--seed", default=str(ASSETS / "seed_tags.json"))
    ap.add_argument("--compare-prompts", action="store_true")
    ap.add_argument("--current", default="0.115,0.035,4", help="상세 출력할 현재 설정 thr,margin,topk")
    args = ap.parse_args()

    gt = {k: v for k, v in json.loads(Path(args.ground_truth).read_text(encoding="utf-8")).items() if not k.startswith("_")}
    names = [n for n in gt if (Path(args.photos) / n).exists()]
    media = {}
    for line in open(args.media_ids, encoding="utf-8"):
        m = re.search(r"_id=(\d+), _display_name=(.+)$", line.strip())
        if m:
            media[m.group(2)] = f"content://media/external/images/media/{m.group(1)}"
    coco = coco_tag_names()
    con = sqlite3.connect(args.db)
    yolo = {}
    for n in names:
        rows = con.execute(
            "SELECT t.tagNameEn, m.confidence FROM photo_tag_map m JOIN tag_master t USING(tagId) "
            "WHERE m.photoUri=? AND m.source='AI'", (media.get(n, ""),)).fetchall()
        yolo[n] = {en for en, c in rows if c >= YOLO_MIN_CONFIDENCE and en in coco}

    seed = json.loads(Path(args.seed).read_text(encoding="utf-8"))
    tag_ko, tag_emb = {}, {}
    for it in seed:
        en = it["en"].lower()
        if en in AUTO_TAG_EXCLUDED_EN or en in tag_ko:
            continue
        tag_ko[en] = it["ko"]
        tag_emb[en] = np.array(it["emb"], dtype=np.float32)
    tag_en = list(tag_ko)

    g = Graphos()
    img = np.array([g.embed_image_file(Path(args.photos) / n) for n in names])
    variants = {"seed_tags.json": np.array([tag_emb[e] for e in tag_en])}
    if args.compare_prompts:
        def norm(m): return m / np.linalg.norm(m, axis=1, keepdims=True)
        ko = np.array([g.embed_text(tag_ko[e]) for e in tag_en])
        en = np.array([g.embed_text(e) for e in tag_en])
        variants.update({
            "ko": ko, "ko 사진": np.array([g.embed_text(tag_ko[e] + " 사진") for e in tag_en]),
            "a photo of en": np.array([g.embed_text("a photo of " + e) for e in tag_en]),
            "en": en, "ko+en": norm(ko + en),
        })
    for name, T in variants.items():
        sim = img @ T.T
        rows = []
        for thr in np.arange(0.08, 0.20, 0.005):
            for m in [0.01, 0.015, 0.02, 0.025, 0.03, 0.04, 0.05, 0.06, 0.08]:
                for k in [3, 4, 6]:
                    rows.append((thr, m, k) + simulate(sim, names, tag_en, tag_ko, gt, yolo, coco, thr, m, k))
        best = max(rows, key=lambda x: x[5])
        line = f"{name:16s} F1최고: thr={best[0]:.3f} m={best[1]} k={best[2]} → R {best[3]:.1%} P {best[4]:.1%} F1 {best[5]:.1%}"
        high_r = [x for x in rows if x[3] >= 0.975]
        if high_r:
            b = max(high_r, key=lambda x: (x[4], -x[0]))
            line += f" | R>=97.5%: thr={b[0]:.3f} m={b[1]} k={b[2]} → P {b[4]:.1%}"
        print(line)
    thr, m, k = (float(x) for x in args.current.split(","))
    sim = img @ variants["seed_tags.json"].T
    print(f"\n현재 설정 thr={thr} margin={m} topK={int(k)} (seed_tags.json):")
    r, p, f = simulate(sim, names, tag_en, tag_ko, gt, yolo, coco, thr, m, int(k), verbose=True)
    print(f"→ recall {r:.1%} precision {p:.1%} F1 {f:.1%}  ({len(names)}장)")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
