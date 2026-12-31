"""Two classes that both declare `value`, so a receiver has to be told apart."""


class Box:
    @property
    def value(self) -> int:
        return 1


class Other:
    @property
    def value(self) -> int:
        return 2
