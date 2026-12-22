# -*- coding: utf-8 -*-
"""
Tier2(벡터 검색) 정확도 측정 — 모델을 바꿀 때 전/후를 숫자로 비교하려고 만들었다(2026-12-15).
앱(TagRepository.vectorSearch)과 같은 방식으로 계산한다: 질의 임베딩 · 사진 임베딩 내림차순,
컷오프 max(FLOOR, 최고점 - MARGIN).

지표
- Top-1: 정답(relevant) 중 하나가 1위인 질의 비율
- MRR: 첫 정답 순위의 역수 평균
- 컷오프 정밀도: 앱 컷오프를 통과한 결과 중 정답 비율(화면에 실제로 보이는 것의 질)
- 대조군 평균 결과 수: no_match 질의(맞는 사진 없음)에서 컷오프를 통과한 장수(적을수록 좋음)

사용법(사진은 adb pull /sdcard/Pictures 로 받은 폴더):
    python tools/search_eval.py --photos pics/
    python tools/search_eval.py --photos pics/ --margin 0.03 --floor 0.05 -v
"""
import argparse
import json
import sys
from pathlib import Path

import numpy as np

from graphos_onnx import Graphos, ASSETS


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--photos", required=True)
    ap.add_argument("--truth", default=str(Path(__file__).parent / "search_ground_truth.json"))
    ap.add_argument("--floor", type=float, default=0.11)   # TagRepository.VECTOR_SEARCH_FLOOR
    ap.add_argument("--margin", type=float, default=0.03)  # TagRepository.VECTOR_SEARCH_RELATIVE_MARGIN
    ap.add_argument("-v", "--verbose", action="store_true")
    args = ap.parse_args()

    truth = {k: v for k, v in json.loads(Path(args.truth).read_text(encoding="utf-8")).items() if not k.startswith("_")}
    photos = sorted(p for p in Path(args.photos).iterdir() if p.suffix.lower() in (".jpg", ".jpeg", ".png", ".webp"))
    names = [p.name for p in photos]
    missing = {n for q in truth.values() for n in q.get("relevant", [])} - set(names)
    if missing:
        sys.exit(f"정답지에 있는데 사진 폴더에 없는 파일: {sorted(missing)}")

    tok = json.loads((ASSETS / "graphos_tokenizer.json").read_text(encoding="utf-8")).get("model_version", "?")
    g = Graphos()
    img = np.array([g.embed_image_file(p) for p in photos])
    print(f"모델: {tok} / 사진 {len(names)}장 / 컷오프 max({args.floor}, best-{args.margin})\n")

    top1 = rr = 0.0
    n_q = 0
    shown = shown_ok = 0
    control_counts = []
    for q, spec in truth.items():
        s = img @ g.embed_text(q)
        order = np.argsort(-s)
        cutoff = max(args.floor, float(s[order[0]]) - args.margin)
        passed = [names[i] for i in order if s[i] >= cutoff]
        if spec.get("no_match"):
            control_counts.append(len(passed))
            if args.verbose:
                print(f"[대조] {q}: {len(passed)}장 (best {s[order[0]]:.3f})")
            continue
        rel = set(spec["relevant"])
        rank = next(r for r, i in enumerate(order, 1) if names[i] in rel)
        n_q += 1
        top1 += rank == 1
        rr += 1 / rank
        shown += len(passed)
        shown_ok += sum(n in rel for n in passed)
        if args.verbose:
            mark = "OK " if rank == 1 else f"#{rank}"
            print(f"[{mark}] {q}: 정답 {s[[names.index(n) for n in rel]].max():.3f} / 1위 {names[order[0]][:28]} {s[order[0]]:.3f} / 표시 {len(passed)}장")

    print(f"\nTop-1        : {top1 / n_q:.1%} ({int(top1)}/{n_q})")
    print(f"MRR          : {rr / n_q:.3f}")
    print(f"컷오프 정밀도 : {shown_ok / shown:.1%} ({shown_ok}/{shown}, 질의당 평균 {shown / n_q:.1f}장 표시)")
    if control_counts:
        print(f"대조군(맞는 사진 없음) 평균 결과 수: {np.mean(control_counts):.1f}장 {control_counts}")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
