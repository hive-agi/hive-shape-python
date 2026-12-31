"""Every occurrence of `load` below is a DIFFERENT binding but one."""
import json
import os.path as osp
from collections import OrderedDict

from .other import helper


def load(path):
    """The declaration every scope law is measured against."""
    return json.loads(open(path).read())


def shadowed(load):
    """The parameter shadows the module-level `load`."""
    return load()


def comprehended(items):
    return [load for load in items]


class Holder:
    load = 1

    def method(self):
        return load()

    def attribute(self):
        return self.load


def uses(path):
    d = OrderedDict()
    return len(d) + load(osp.join(path, "x")) + helper()
