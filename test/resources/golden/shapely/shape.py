"""Shapes."""

from shapely.store import Store


def area(width: float, height: float) -> float:
    return width * height


def describe(store: Store) -> str:
    return store.name
