"""Storage for shapes."""

import os
from typing import Any


class Store:
    """Keeps shapes on disk."""

    def __init__(self, root: str) -> None:
        self.root = root

    @property
    def name(self) -> str:
        """The store's own name."""
        return os.path.basename(self.root)

    def save(self, shape: Any) -> str:
        path = os.path.join(self.root, self.name)
        return path


class Cache(Store):
    """A Store that forgets."""

    def save(self, shape: Any) -> str:
        return ""


def open_store(root: str) -> Store:
    """Open a store at root."""
    return Store(root)
