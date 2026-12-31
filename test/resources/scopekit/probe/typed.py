"""Receivers whose type the author already wrote down."""
from .holder import Box, Other


def reads(b: Box) -> int:
    return b.value


def misreads(o: Other) -> int:
    return o.value


def unannotated(x):
    return x.value


def collected(items: list[Box]) -> int:
    return items.value


def forward(b: "Box") -> int:
    return b.value
