import pytest
from app.knowledge.chunking import chunk


def test_deterministic_overlap_and_progress():
    text = "một hai ba bốn năm sáu bảy tám chín mười"
    parts = chunk(text, tokens=20, overlap=8)
    assert parts == chunk(text, tokens=20, overlap=8)
    assert len(parts) > 1
    assert parts[0].split()[-1] in parts[1].split()


def test_invalid_overlap():
    with pytest.raises(ValueError):
        chunk("text", tokens=10, overlap=10)


def test_heading_stays_with_paragraph():
    parts = chunk("intro words end\n# Heading\nparagraph follows here", tokens=23, overlap=3)
    assert any("# Heading\nparagraph" in part for part in parts)


def test_oversized_word_is_bounded():
    from app.knowledge.chunking import token_estimate

    assert all(token_estimate(part) <= 20 for part in chunk('x' * 100, 20, 3))
