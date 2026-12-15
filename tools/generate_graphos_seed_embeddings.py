# -*- coding: utf-8 -*-
"""
app/src/main/assets/graphos/seed_tags.json(씨앗 태그 [{ko, en, emb}])의 emb를 Graphos SigLIP 2 텍스트
인코더로 다시 계산한다. ko/en 목록은 --source에서 읽는다(기본: 출력 파일 자신 — 태그를 추가하려면
seed_tags.json에 {"ko","en","emb":[]} 항목을 넣고 이 스크립트를 돌리면 된다).

태그 임베딩 = normalize(embed(한국어 태그명) + embed(영문명)) — 앱의 GraphosEngine.embedTag와 같다.
2026-12-15에 43장 정답지(tools/ground_truth.json)로 비교한 결과(simulate_tagging_thresholds.py,
YOLO 억제·병합 포함, 각 방식의 F1 최고 지점):
    한국어 태그명 단독      R 82.9% / P 76.5% / F1 79.6%
    "<한국어> 사진"         R 80.5% / P 76.6% / F1 78.5%
    "a photo of <영문>"     R 85.4% / P 73.3% / F1 78.8%
    영문명 단독             R 82.9% / P 77.9% / F1 80.3%
    한국어+영문 앙상블      R 87.8% / P 77.0% / F1 82.1%   ← 채택
같은 en이 여러 번 나오면(예: 강아지/개 → dog) TagMaster엔 en당 한 행만 들어가므로 첫 항목의 ko로 계산한 값을 공유한다.

사용법:
    python tools/generate_graphos_seed_embeddings.py                       # 제자리 재계산
    python tools/generate_graphos_seed_embeddings.py --source app/src/main/assets/mobileclip/seed_tags.json
"""
import argparse
import json
import sys
from pathlib import Path

from graphos_onnx import ASSETS, Graphos


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--source", default=str(ASSETS / "seed_tags.json"), help="ko/en 목록을 읽을 JSON([{ko,en,...}])")
    ap.add_argument("--out", default=str(ASSETS / "seed_tags.json"))
    args = ap.parse_args()

    items = json.loads(Path(args.source).read_text(encoding="utf-8"))
    g = Graphos()
    primary_ko: dict[str, str] = {}
    for it in items:
        primary_ko.setdefault(it["en"].lower(), it["ko"])
    cache = {}
    out = []
    for it in items:
        en = it["en"].lower()
        if en not in cache:
            cache[en] = g.embed_tag(primary_ko[en], en)
        out.append({"ko": it["ko"], "en": it["en"], "emb": [float("%.7g" % x) for x in cache[en]]})
    Path(args.out).write_text(json.dumps(out, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
    print(f"{len(out)}개 항목(고유 en {len(cache)}개, {len(next(iter(cache.values())))}차원) → {args.out}")

    # 간단한 자기 검증: "강아지" 태그 임베딩과 문장 임베딩이 다른 태그보다 가까워야 한다.
    q = g.embed_text("강아지 사진")
    best = sorted(cache.items(), key=lambda kv: -float(q @ kv[1]))[:3]
    print("'강아지 사진'과 가까운 태그:", [(en, round(float(q @ v), 3)) for en, v in best])


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
