"""Reciprocal rank fusion for independently ranked result lists."""


def fuse(rankings, k=60):
    if k <= 0:
        raise ValueError("k must be positive")
    scores = {}
    for ranking in rankings:
        seen = set()
        for rank, item in enumerate(ranking, 1):
            if item not in seen:
                scores[item] = scores.get(item, 0.0) + 1.0 / (k + rank)
                seen.add(item)
    return scores
