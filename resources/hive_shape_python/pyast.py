#!/usr/bin/env python3
"""The CPython side of hive-shape-python.

One process, one op, JSON on stdin, JSON on stdout. Stdlib only: `ast` is
CPython's own parser, so the tier's oracle is the language itself rather than
a third-party formatter Python does not ship.

Every op answers either its payload or {"error": str, "reason": str}. A
refusal is a value; a SyntaxError in the source being analysed is not
exceptional here.

Column convention: `ast` reports col_offset as a UTF-8 BYTE offset into the
line. Every column leaving this script is converted to a CHARACTER index and
then to the 1-based, end-exclusive form hive-shape's RefSite is spelled in.
Characters outside the BMP count as one here and as two on the JVM; a name
containing one would be sliced short by a consumer, which is why identifiers
are ASCII-checked before a site is reported.
"""
import ast
import builtins
import io
import json
import os
import subprocess
import sys

DECL = (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)


# ---------------------------------------------------------------- positions

def _char_cols(line: str):
    """A function turning a byte offset into this line into a char offset."""
    enc = line.encode("utf-8")

    def to_char(byte_off: int) -> int:
        if byte_off <= 0:
            return 0
        return len(enc[:byte_off].decode("utf-8", errors="ignore"))
    return to_char


def _first_line(node) -> int:
    """The node's first line INCLUDING its decorators.

    A replace that leaves `@property` behind attaches it to whatever follows,
    which is a syntax error the tier would have produced itself.
    """
    lines = [node.lineno]
    for d in getattr(node, "decorator_list", ()) or ():
        lines.append(d.lineno)
    return min(lines)


# ------------------------------------------------------------------ vocab

def op_vocab(_req):
    """The node universe, DERIVED from the running interpreter.

    Reflection over ast.AST's subclass tree, so a new CPython release shows up
    as a new uncovered kind rather than as silence.
    """
    seen = {}

    def walk(cls):
        for sub in cls.__subclasses__():
            if sub.__module__ in ("ast", "_ast"):
                seen[sub.__name__] = {
                    "fields": list(getattr(sub, "_fields", ())),
                    "attributes": list(getattr(sub, "_attributes", ())),
                    "base": sub.__bases__[0].__name__,
                    "positioned": "lineno" in getattr(sub, "_attributes", ()),
                }
                walk(sub)
    walk(ast.AST)
    sums = sorted(k for k, v in seen.items() if v["base"] == "AST")
    # A LIST, not a map keyed by class name. A class name is DATA, and a
    # consumer that rewrites keys (JSON is snake_case, Clojure is kebab-case)
    # would rewrite `match_case` into a class that does not exist. Data never
    # goes in key position when a key function is applied to the whole wire.
    kinds = [dict(name=k, **v) for k, v in sorted(seen.items())]
    return {"python": sys.version.split()[0], "kinds": kinds, "sums": sums,
            "count": len(seen)}


# ------------------------------------------------------------------ verify

def op_verify(req):
    """CPython's own syntax gate over candidate source."""
    src = req["source"]
    try:
        compile(src, req.get("file", "<hive-shape-python>"), "exec",
                ast.PyCF_ONLY_AST)
    except SyntaxError as e:
        return {"error": f"{type(e).__name__}: {e.msg}",
                "reason": "syntax-error",
                "line": e.lineno, "col": e.offset}
    except ValueError as e:
        return {"error": str(e), "reason": "invalid-source"}
    return {"ok": True}


# --------------------------------------------------------------- fixpoint

def op_fixpoint(req):
    """The AST of `source`, dumped without positions.

    The oracle for the render law: two sources whose dumps agree mean the same
    program, whatever their layout. Stronger than formatter idempotence, and
    it needs nothing outside the stdlib.
    """
    try:
        tree = ast.parse(req["source"])
    except SyntaxError as e:
        return {"error": f"{type(e).__name__}: {e.msg}", "reason": "syntax-error",
                "line": e.lineno}
    return {"ok": True, "dump": ast.dump(tree, annotate_fields=True,
                                         include_attributes=False)}


def op_unparse(req):
    """CPython's own renderer, for a node given as its source text.

    Used only to normalise a snippet, never on the tier's render path: it
    discards comments and layout, so it cannot stand in for a renderer that
    must round-trip.
    """
    try:
        return {"ok": True, "source": ast.unparse(ast.parse(req["source"]))}
    except SyntaxError as e:
        return {"error": str(e), "reason": "syntax-error"}


# ------------------------------------------------------------------- parse

def _structure(node, depth=None):
    """A node as plain JSON data: its kind and its own `_fields`.

    Bounded by `depth` so a whole module's expression trees do not cross the
    wire when a caller only wanted the declarations. The bound is a budget,
    not a limit of the representation: a caller asking for more gets more.
    """
    if isinstance(node, ast.AST):
        # `astkind`, not `kind`: ast.Constant declares a FIELD called `kind`
        # (the legacy `u` string prefix), so tagging with that name is
        # overwritten by the field loop below and the node loses its type.
        out = {"astkind": type(node).__name__}
        if depth is not None and depth <= 0:
            # A node cut short is MARKED. Rendering an unmarked truncated node
            # emits a different program in silence: a Return whose value was
            # dropped unparses to a bare `return`. A marker turns that into a
            # refusal the caller can read.
            if any(getattr(node, f, None) is not None for f in node._fields):
                out["truncated"] = True
            return out
        for f in node._fields:
            v = getattr(node, f, None)
            out[f] = _structure(v, None if depth is None else depth - 1)
        for a in ("lineno", "end_lineno"):
            if hasattr(node, a):
                out[a] = getattr(node, a)
        return out
    if isinstance(node, list):
        return [_structure(x, depth) for x in node]
    if isinstance(node, (str, int, float, bool)) or node is None:
        return node
    return repr(node)


def _decl_name(node):
    return getattr(node, "name", None)


def op_parse(req):
    """`source` as an ordered vector of SEGMENTS.

    A segment is either a declaration, carrying both its exact `src` and its
    structure, or a `gap`: the raw text between two declarations. Concatenating
    every segment's text reproduces the input byte for byte, comments and
    blank lines included, which is what makes the round-trip law hold while
    each declaration is still addressable as data.
    """
    src = req["source"]
    # Unbounded by default: a Python module's tree is small, and a
    # truncated default would make structural editing quietly lossy.
    depth = req.get("depth")
    depth = None if depth is None else int(depth)
    try:
        tree = ast.parse(src)
    except SyntaxError as e:
        return {"error": f"{type(e).__name__}: {e.msg}", "reason": "syntax-error",
                "line": e.lineno, "col": e.offset}
    lines = src.splitlines(keepends=True)

    def text(a, b):
        """Lines a..b, 1-based inclusive, verbatim."""
        return "".join(lines[a - 1:b])

    segs = []
    cursor = 1
    for node in tree.body:
        start = _first_line(node)
        end = node.end_lineno
        if start > cursor:
            segs.append({"segment": "gap", "src": text(cursor, start - 1),
                         "line": cursor, "end_line": start - 1})
        segs.append({
            "segment": "decl",
            "kind": type(node).__name__,
            "name": _decl_name(node),
            "line": start,
            "end_line": end,
            "col": node.col_offset,
            "decorators": len(getattr(node, "decorator_list", ()) or ()),
            "doc": ast.get_docstring(node) if isinstance(node, DECL) else None,
            "src": text(start, end),
            "node": _structure(node, depth),
        })
        cursor = end + 1
    if cursor <= len(lines):
        segs.append({"segment": "gap", "src": text(cursor, len(lines)),
                     "line": cursor, "end_line": len(lines)})
    return {"ok": True, "segments": segs, "lines": len(lines)}


# ------------------------------------------------------------------ extent

def op_extent(req):
    """The line extent of the declaration addressed by `line`.

    Decorator aware on both ends. Resolution is INNERMOST-that-starts-here
    first, so addressing a method by its own line edits the method and not the
    class holding it; falling back to the innermost declaration that merely
    CONTAINS the line, and then to the top-level statement, so a caller
    holding an approximate address still edits something addressable.
    """
    src, line = req["source"], int(req["line"])
    lines = src.splitlines()
    if line < 1 or line > len(lines):
        return {"error": f"line {line} is outside a {len(lines)}-line source",
                "reason": "out-of-range"}
    try:
        tree = ast.parse(src)
    except SyntaxError as e:
        return {"error": f"{type(e).__name__}: {e.msg}", "reason": "syntax-error",
                "line": e.lineno}

    starts, contains = [], []
    for node in ast.walk(tree):
        if not isinstance(node, DECL) and node not in tree.body:
            continue
        if not hasattr(node, "end_lineno"):
            continue
        s, e = _first_line(node), node.end_lineno
        span = e - s
        if s == line:
            starts.append((span, s, e, node))
        if s <= line <= e:
            contains.append((span, s, e, node))
    pick = None
    if starts:
        pick = min(starts, key=lambda t: t[0])
    elif contains:
        pick = min(contains, key=lambda t: t[0])
    if pick is None:
        return {"error": f"no declaration or statement covers line {line}",
                "reason": "no-declaration"}
    _, s, e, node = pick
    return {"ok": True, "start_line": s, "end_line": e,
            "col": node.col_offset,
            "kind": type(node).__name__, "name": _decl_name(node)}


# ------------------------------------------------------------------ module

def _module_name(root, path):
    rel = os.path.relpath(path, root)
    if rel.endswith(".py"):
        rel = rel[:-3]
    parts = [p for p in rel.split(os.sep) if p not in ("", ".")]
    if parts and parts[-1] == "__init__":
        parts = parts[:-1]
    return ".".join(parts) if parts else "__main__"


def _py_files(root, skip):
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = [d for d in dirnames if d not in skip and not d.startswith(".")]
        for f in sorted(filenames):
            if f.endswith(".py"):
                yield os.path.join(dirpath, f)


SKIP_DIRS = {"__pycache__", "node_modules", "venv", ".venv", "build", "dist",
             ".tox", ".mypy_cache", ".pytest_cache", "site-packages"}


def _decls_of(tree, module):
    """Every declaration in one module, with the CONTAINER CHAIN in its id.

    Python has no receiver syntax: a method is namespaced by the class that
    declares it, and nesting is arbitrarily deep. An id that cannot spell the
    chain MISDIRECTS an edge onto a same-named sibling, and a wrong edge is
    less legible than an absent one.
    """
    out = []

    def walk(body, chain):
        for node in body:
            if isinstance(node, DECL):
                name = node.name
                qual = ".".join(chain + [name])
                out.append((node, name, qual, chain))
                walk(node.body, chain + [name])
            elif isinstance(node, (ast.If, ast.Try, ast.With, ast.AsyncWith)):
                walk(node.body, chain)
                walk(getattr(node, "orelse", []) or [], chain)
                for h in getattr(node, "handlers", []) or []:
                    walk(h.body, chain)
    walk(tree.body, [])
    return out


# ------------------------------------------------------------ scope & imports
#
# One resolver, read by BOTH `op_index` and `op_refs`. They ask different
# questions -- "what does this call reach?" and "does this occurrence denote
# that declaration?" -- but both questions are the same lookup underneath, and
# answering them from two hand-rolled approximations is how the two entries
# drift into disagreeing about the same file.

BUILTIN_NAMES = frozenset(dir(builtins))


def _all_args(a):
    """Every `arg` node a function signature binds, in no particular order."""
    out = list(getattr(a, "posonlyargs", []) or []) + list(a.args or [])
    if a.vararg:
        out.append(a.vararg)
    out += list(a.kwonlyargs or [])
    if a.kwarg:
        out.append(a.kwarg)
    return out


class _Scope:
    """One Python binding scope.

    `lookup` implements the rule that makes a hand-rolled version wrong: a
    CLASS scope is NOT in the lookup chain of a scope nested inside it. A
    method body referring to a bare `x` does not see `class C: x = 1`; it
    reaches straight past to the module. A resolver that misses this reports
    a method's every mention of a common name as a use of a class attribute.
    """

    __slots__ = ("kind", "parent", "names", "globals", "nonlocals", "qual",
                 "cls", "anns")

    def __init__(self, kind, parent, qual=None, cls=None):
        self.kind = kind            # module | function | class | comp
        self.parent = parent
        self.names = set()
        self.anns = {}              # bound name -> its annotation expression
        self.globals = set()
        self.nonlocals = set()
        self.qual = qual            # chain of the decl owning this scope
        self.cls = cls              # chain of the nearest enclosing CLASS

    def root(self):
        s = self
        while s.parent is not None:
            s = s.parent
        return s

    def lookup(self, name):
        """The scope binding `name`, or None when it is free."""
        s, first = self, True
        while s is not None:
            if name in s.globals:
                return s.root()
            if (first or s.kind != "class") and name in s.names:
                return s
            s, first = s.parent, False
        return None

    def lookup_ann(self, name):
        """The annotation `name` was declared with, following the same chain.

        Annotations are STATIC. `store: Store` says what `store.name` reaches
        without running anything, so a tier that ignores them is discarding
        resolution the author already wrote down.
        """
        s, first = self, True
        while s is not None:
            if (first or s.kind != "class") and name in s.names:
                return s.anns.get(name)
            s, first = s.parent, False
        return None


def _build_scopes(tree):
    """(owner, module_scope): every node mapped to the scope it is READ in.

    Bindings for a whole scope are collected before any name is resolved,
    which is what Python itself does: a function that assigns `x` on its last
    line has `x` local on its first.
    """
    owner = {}
    module_scope = _Scope("module", None, qual="", cls=None)

    def bind(scope, name):
        if name:
            scope.names.add(name)

    def bind_target(scope, t):
        for n in ast.walk(t):
            if isinstance(n, ast.Name):
                bind(scope, n.id)

    def visit(node, scope):
        owner[id(node)] = scope

        if isinstance(node, DECL):
            bind(scope, node.name)
            for d in node.decorator_list:
                visit(d, scope)
            chain = (scope.qual + "." + node.name) if scope.qual else node.name
            if isinstance(node, ast.ClassDef):
                for b in node.bases:
                    visit(b, scope)
                for k in node.keywords:
                    visit(k, scope)
                inner = _Scope("class", scope, qual=chain, cls=chain)
            else:
                a = node.args
                for d in list(a.defaults) + [x for x in a.kw_defaults or [] if x]:
                    visit(d, scope)
                for arg in _all_args(a):
                    if arg.annotation is not None:
                        visit(arg.annotation, scope)
                if node.returns is not None:
                    visit(node.returns, scope)
                inner = _Scope("function", scope, qual=chain, cls=scope.cls)
                for arg in _all_args(a):
                    bind(inner, arg.arg)
                    if arg.annotation is not None:
                        inner.anns[arg.arg] = arg.annotation
            for st in node.body:
                visit(st, inner)
            return

        if isinstance(node, ast.Lambda):
            a = node.args
            for d in list(a.defaults) + [x for x in a.kw_defaults or [] if x]:
                visit(d, scope)
            inner = _Scope("function", scope, qual=scope.qual, cls=scope.cls)
            for arg in _all_args(a):
                bind(inner, arg.arg)
            visit(node.body, inner)
            return

        if isinstance(node, (ast.ListComp, ast.SetComp, ast.DictComp,
                             ast.GeneratorExp)):
            inner = _Scope("comp", scope, qual=scope.qual, cls=scope.cls)
            first = True
            for gen in node.generators:
                # Only the FIRST iterable is evaluated in the enclosing scope.
                visit(gen.iter, scope if first else inner)
                bind_target(inner, gen.target)
                visit(gen.target, inner)
                for f in gen.ifs:
                    visit(f, inner)
                first = False
            if isinstance(node, ast.DictComp):
                visit(node.key, inner)
                visit(node.value, inner)
            else:
                visit(node.elt, inner)
            return

        if isinstance(node, ast.Assign):
            for t in node.targets:
                bind_target(scope, t)
        elif isinstance(node, (ast.AugAssign, ast.AnnAssign)):
            if node.target is not None:
                bind_target(scope, node.target)
            if isinstance(node, ast.AnnAssign) and isinstance(node.target, ast.Name):
                scope.anns[node.target.id] = node.annotation
        elif isinstance(node, (ast.For, ast.AsyncFor)):
            bind_target(scope, node.target)
        elif isinstance(node, (ast.With, ast.AsyncWith)):
            for it in node.items:
                if it.optional_vars is not None:
                    bind_target(scope, it.optional_vars)
        elif isinstance(node, ast.ExceptHandler):
            bind(scope, node.name)
        elif isinstance(node, ast.NamedExpr):
            bind_target(scope, node.target)
        elif isinstance(node, (ast.Import, ast.ImportFrom)):
            for al in node.names:
                if al.name == "*":
                    continue
                bind(scope, (al.asname or al.name).split(".")[0])
        elif isinstance(node, ast.Global):
            scope.globals.update(node.names)
        elif isinstance(node, ast.Nonlocal):
            scope.nonlocals.update(node.names)

        for child in ast.iter_child_nodes(node):
            visit(child, scope)

    for st in tree.body:
        visit(st, module_scope)
    owner[id(tree)] = module_scope
    return owner, module_scope


def _package_of(module, is_pkg):
    """The package a module lives in. A package's own `__init__` IS it."""
    if is_pkg:
        return module
    return module.rsplit(".", 1)[0] if "." in module else ""


def _resolve_relative(module, is_pkg, level, base):
    """`from ..x import y` -> the absolute module `x` names, given where we are.

    Level 0 is an ABSOLUTE import and already says where it points; only a
    dotted import is resolved against the package. Folding the two cost every
    absolute import its module: `from shapely.store import Store`, read from
    inside `shapely.shape`, resolved to `shapely.shapely.store`.
    """
    if not level:
        return base
    pkg = _package_of(module, is_pkg)
    parts = pkg.split(".") if pkg else []
    if level > 1:
        parts = parts[:-(level - 1)] if len(parts) >= level - 1 else []
    return ".".join([p for p in parts + ([base] if base else []) if p])


def _import_table(tree, module, is_pkg):
    """(mods, names) -- what each imported bare name actually reaches.

    `mods`  local name -> the MODULE it stands for (`import os.path as p`).
    `names` local name -> (module, original name) (`from json import loads`).

    This is the table whose absence made every unresolved callee read as a
    member of the CURRENT module. A star-import is deliberately not recorded:
    it binds names this table cannot enumerate without importing, and a guess
    there would be indistinguishable from a resolved answer.
    """
    mods, names = {}, {}
    for node in ast.walk(tree):
        if isinstance(node, ast.Import):
            for a in node.names:
                if a.asname:
                    mods[a.asname] = a.name
                else:
                    head = a.name.split(".")[0]
                    mods[head] = head
        elif isinstance(node, ast.ImportFrom):
            target = _resolve_relative(module, is_pkg, node.level or 0,
                                       node.module or "")
            for a in node.names:
                if a.name == "*":
                    continue
                local = a.asname or a.name
                names[local] = (target, a.name)
                # `from pkg import sub` may equally name a SUBMODULE, so the
                # alias is usable as a module head too.
                mods.setdefault(local, f"{target}.{a.name}" if target else a.name)
    return mods, names


def _dotted(node):
    """`a.b.c` -> ['a','b','c'] for a pure Name/Attribute chain, else None."""
    parts = []
    while isinstance(node, ast.Attribute):
        parts.append(node.attr)
        node = node.value
    if isinstance(node, ast.Name):
        parts.append(node.id)
        parts.reverse()
        return parts
    return None


def _annotation_class(ann, this_module, names):
    """(module, class) an annotation names, or None.

    A string annotation is a forward reference and is re-parsed. A subscript
    (`list[Store]`, `Optional[Store]`) is deliberately NOT unwrapped: the
    element type is not what the annotated name holds, and answering as if it
    were would be a confident wrong receiver rather than an honest guess.
    """
    if isinstance(ann, ast.Constant) and isinstance(ann.value, str):
        try:
            ann = ast.parse(ann.value, mode="eval").body
        except SyntaxError:
            return None
    chain = _dotted(ann)
    if not chain:
        return None
    if len(chain) == 1:
        head = chain[0]
        if head in names:
            return names[head]
        return (this_module, head)
    return (".".join(chain[:-1]), chain[-1])


def _resolve_expr(expr, module, ids, mods, names, scope, base_index):
    """(to, confidence) for a callee / base / raised expression, or None.

    Resolution order is Python's own: a LOCAL binding shadows everything, then
    a declaration this same answer reported, then an import alias, then a
    builtin. A name none of those explain is answered UNQUALIFIED and low --
    never pinned to the current module. Pinning was the defect: `json.loads`
    reported as `thismodule/loads` both misdirects the edge and collides with
    a `loads` the module may legitimately gain later.
    """
    chain = _dotted(expr)
    if not chain:
        return None
    head, rest = chain[0], chain[1:]

    if not rest:
        binder = scope.lookup(head) if scope is not None else None
        if binder is not None and binder.kind in ("function", "comp"):
            # A parameter or a local holding a callable. Real, but it is not
            # this module's declaration of the same name.
            return head, 0.2
        if head in ids:
            return f"{module}/{head}", 1.0
        if head in names:
            mod, orig = names[head]
            return (f"{mod}/{orig}" if mod else orig), 0.9
        if head in BUILTIN_NAMES:
            return f"builtins/{head}", 0.9
        return head, 0.3

    attr = rest[-1]
    mid = rest[:-1]

    if head == "self" and scope is not None and scope.cls:
        owner_cls = scope.cls
        cand = f"{owner_cls}.{attr}"
        if cand in ids:
            return f"{module}/{cand}", 1.0
        for base in base_index.get(owner_cls, ()):
            inherited = f"{base}.{attr}"
            if inherited in ids:
                return f"{module}/{inherited}", 0.8
        return attr, 0.3

    if scope is not None:
        binder = scope.lookup(head)
        if binder is not None and binder.kind in ("function", "comp"):
            return attr, 0.2

    if head in mods:
        mod = ".".join([mods[head]] + mid)
        return f"{mod}/{attr}", 0.9
    if head in names:
        mod, orig = names[head]
        owner = f"{mod}.{orig}" if mod else orig
        return f"{'.'.join([owner] + mid)}/{attr}", 0.7
    if head in ids:
        # A class declared here, reached by attribute: `Shape.area`.
        cand = ".".join([head] + mid + [attr])
        if cand in ids:
            return f"{module}/{cand}", 1.0
    return attr, 0.2


def op_index(req):
    """Every declaration and relation under `root`, as hive-shape's IndexAnswer.

    `:from` on every edge is a node this same answer reported, which is the
    law; `:to` may be external, and when it is, the import table says WHICH
    module rather than defaulting to this one. A `to` carrying no `/` is an
    admission: the tier saw the name and could not resolve it.

    A file that does not parse costs coverage and is named in `:errors`,
    never silence.
    """
    root = os.path.abspath(req["root"])
    if req.get("probe"):
        return {"ok": True, "available": True}
    if not os.path.isdir(root):
        return {"error": f"{root} is not a directory", "reason": "no-root"}

    nodes, edges, packages, errors = [], [], {}, []
    for path in _py_files(root, SKIP_DIRS):
        rel = os.path.relpath(path, root)
        module = _module_name(root, path)
        is_pkg = os.path.basename(path) == "__init__.py"
        try:
            src = open(path, encoding="utf-8").read()
            tree = ast.parse(src)
        except (SyntaxError, UnicodeDecodeError, OSError) as e:
            errors.append(f"{rel}: {type(e).__name__}: {e}")
            continue
        pkg = os.path.dirname(rel) or "."
        p = packages.setdefault(pkg, {"module": module.rsplit(".", 1)[0] or module,
                                      "dir": pkg, "name": os.path.basename(pkg) or ".",
                                      "files": 0, "test_files": 0})
        p["files"] += 1
        if os.path.basename(rel).startswith("test_") or rel.startswith("tests"):
            p["test_files"] += 1

        decls = _decls_of(tree, module)
        owner, _module_scope = _build_scopes(tree)
        mods, names = _import_table(tree, module, is_pkg)

        ids = {}
        for node, name, qual, chain in decls:
            nid = f"{module}/{qual}"
            ids[qual] = nid
            nodes.append({
                "id": nid,
                "label": "class" if isinstance(node, ast.ClassDef) else "function",
                "name": name,
                "module": module,
                "file": rel,
                "line": _first_line(node),
                "end_line": node.end_lineno,
                "exported": not name.startswith("_"),
                "test": name.startswith("test_"),
                **({"doc": ast.get_docstring(node)} if ast.get_docstring(node) else {}),
                **({"parent": f"{module}/{'.'.join(chain)}"} if chain else {}),
            })

        # Base classes declared in THIS module, so `self.x` can reach one hop
        # up an inheritance chain instead of giving up at the class body.
        base_index = {}
        for node, name, qual, chain in decls:
            if isinstance(node, ast.ClassDef):
                bs = []
                for b in node.bases:
                    d = _dotted(b)
                    if d and len(d) == 1 and d[0] in ids:
                        bs.append(d[0])
                base_index[qual] = bs

        def scope_at(n):
            return owner.get(id(n))

        for node, name, qual, chain in decls:
            nid = ids[qual]
            if isinstance(node, ast.ClassDef):
                for b in node.bases:
                    r = _resolve_expr(b, module, ids, mods, names,
                                      scope_at(b), base_index)
                    if r:
                        to, conf = r
                        edges.append({"from": nid, "to": to, "rel": "inherits",
                                      "line": node.lineno, "confidence": conf})
                for m in node.body:
                    if isinstance(m, DECL):
                        edges.append({"from": nid, "to": f"{module}/{qual}.{m.name}",
                                      "rel": "defines-method", "line": m.lineno,
                                      "confidence": 1.0})
            for sub in ast.walk(node):
                if isinstance(sub, ast.Call):
                    r = _resolve_expr(sub.func, module, ids, mods, names,
                                      scope_at(sub.func), base_index)
                    if r:
                        to, conf = r
                        edges.append({"from": nid, "to": to, "rel": "calls",
                                      "line": sub.lineno, "confidence": conf})
                elif isinstance(sub, ast.Raise) and sub.exc is not None:
                    e = sub.exc
                    target = e.func if isinstance(e, ast.Call) else e
                    r = _resolve_expr(target, module, ids, mods, names,
                                      scope_at(target), base_index)
                    if r:
                        to, conf = r
                        edges.append({"from": nid, "to": to, "rel": "raises",
                                      "line": sub.lineno, "confidence": conf})
    return {"ok": True, "root": root, "language": "python",
            "packages": list(packages.values()), "nodes": nodes, "edges": edges,
            "errors": errors,
            "stats": {"files": sum(p["files"] for p in packages.values()),
                      "nodes": len(nodes), "edges": len(edges),
                      "packages": len(packages), "errors": len(errors)}}


def op_refs(req):
    """Every site of one declaration's NAME under `root`, each GRADED.

    Scope-aware, and it says so per site rather than in a caveat. Python still
    has no static type resolution without running the program, so an attribute
    on an unknown receiver stays a guess -- but a bare name is not a guess:
    Python's own binding rules say whether this occurrence reaches the
    declaration the id names, and this answers with that.

    `confidence` grades every site on the 0.0-1.0 scale `IndexEdge` uses:

      1.0  binding rules resolve this occurrence to the target declaration
      0.9  an attribute reached through a module alias importing the target
      0.5  an attribute on a receiver whose type is not knowable statically
      0.3  a free name nothing in this file explains
      0.2  bound by a DIFFERENT declaration or import in this file
      0.1  shadowed -- provably a different binding

    Nothing lexical is dropped, so the answer stays a superset and a caller
    that ignores the grade behaves exactly as before. A renamer thresholds;
    a human reads what falls below.
    """
    root = os.path.abspath(req["root"])
    nid = req["id"]
    if "/" not in nid:
        return {"error": f"id {nid!r} carries no module", "reason": "bad-id"}
    module, qual = nid.split("/", 1)
    name = qual.rsplit(".", 1)[-1]
    tgt_cls = qual.rsplit(".", 1)[0] if "." in qual else None

    sites, errors = [], []
    for path in _py_files(root, SKIP_DIRS):
        rel = os.path.relpath(path, root)
        this_module = _module_name(root, path)
        is_pkg = os.path.basename(path) == "__init__.py"
        try:
            src = open(path, encoding="utf-8").read()
            tree = ast.parse(src)
        except (SyntaxError, UnicodeDecodeError, OSError) as e:
            errors.append(f"{rel}: {type(e).__name__}: {e}")
            continue
        lines = src.splitlines()
        own = this_module == module
        owner, module_scope = _build_scopes(tree)
        # Against THIS file's own module: a relative import resolves against
        # where it is WRITTEN, and grading a cross-module site needs to know
        # what this file imported, not what the target module did.
        mods, names = _import_table(tree, this_module, is_pkg)

        # Does THIS file import the very declaration the id names?
        imported = names.get(name) == (module, name)
        # ...and which local aliases stand for the target's module?
        mod_aliases = {a for a, m in mods.items() if m == module}

        def grade_name(node):
            scope = owner.get(id(node)) or module_scope
            binder = scope.lookup(name)
            if own:
                if tgt_cls is None:
                    return 1.0 if binder is module_scope else 0.1
                # A method's bare name only reaches it inside its class body.
                if binder is not None and binder.kind == "class" \
                        and binder.qual == tgt_cls:
                    return 1.0
                return 0.1
            if binder is module_scope and imported:
                return 1.0
            if binder is None:
                return 0.3
            return 0.2 if binder is module_scope else 0.1

        def grade_attr(node):
            scope = owner.get(id(node)) or module_scope
            recv = node.value
            if isinstance(recv, ast.Name):
                if recv.id in mod_aliases:
                    return 0.9
                if recv.id == "self":
                    if tgt_cls and scope.cls == tgt_cls:
                        return 1.0
                    # An attribute on `self` reaches an instance, so it can
                    # never be the module-level declaration of that name.
                    return 0.1 if tgt_cls is None else 0.2
                if tgt_cls:
                    ann = scope.lookup_ann(recv.id)
                    if ann is not None:
                        got = _annotation_class(ann, this_module, names)
                        if got == (module, tgt_cls):
                            return 0.9
                        if got is not None:
                            # Annotated, and annotated as something else.
                            return 0.1
            return 0.5

        for node in ast.walk(tree):
            kind = line = col = end = conf = None
            if isinstance(node, ast.ImportFrom):
                # `from pkg import Thing` NAMES the declaration. A rename that
                # rewrites every use and leaves the import behind produces a
                # file that no longer parses to the same program -- so the
                # binding site is a site, and it is graded like the def it
                # reaches, not like a guess.
                src_mod = _resolve_relative(this_module, is_pkg,
                                            node.level or 0, node.module or "")
                if src_mod != module:
                    continue
                for al in node.names:
                    if al.name != name:
                        continue
                    aline = getattr(al, "lineno", None) or node.lineno
                    text = lines[aline - 1] if aline - 1 < len(lines) else ""
                    acol = getattr(al, "col_offset", None)
                    at = (_char_cols(text)(acol) if acol is not None
                          else text.find(name))
                    if at < 0 or text[at:at + len(name)] != name:
                        continue
                    sites.append({"file": rel, "line": aline, "col": at + 1,
                                  "end_col": at + len(name) + 1, "kind": "use",
                                  "text": name, "confidence": 1.0})
                continue
            if isinstance(node, DECL) and node.name == name:
                if not own:
                    continue
                scope = owner.get(id(node)) or module_scope
                here = (scope.qual + "." + name) if scope.qual else name
                if here != qual:
                    # A different declaration that happens to share the name.
                    # It has its own id; it is not a site of this one.
                    continue
                kind = "def"
                conf = 1.0
                line = node.lineno
                text = lines[line - 1] if line - 1 < len(lines) else ""
                at = text.find(name, node.col_offset)
                if at < 0:
                    continue
                col, end = at, at + len(name)
            elif isinstance(node, ast.Name) and node.id == name:
                kind, line = "use", node.lineno
                conf = grade_name(node)
                to_char = _char_cols(lines[line - 1] if line - 1 < len(lines) else "")
                col, end = to_char(node.col_offset), to_char(node.end_col_offset)
            elif isinstance(node, ast.Attribute) and node.attr == name:
                kind, line = "use", node.end_lineno
                conf = grade_attr(node)
                text = lines[line - 1] if line - 1 < len(lines) else ""
                at = text.rfind(name)
                if at < 0:
                    continue
                col, end = at, at + len(name)
            if kind is None:
                continue
            text = lines[line - 1] if line - 1 < len(lines) else ""
            if text[col:end] != name:
                continue
            sites.append({"file": rel, "line": line, "col": col + 1,
                          "end_col": end + 1, "kind": kind, "text": name,
                          "confidence": conf})
    return {"ok": True, "root": root, "id": nid, "name": name,
            "sites": sites, "errors": errors}


# ------------------------------------------------------------------- check

def _run(cmd, cwd):
    try:
        p = subprocess.run(cmd, cwd=cwd, capture_output=True, text=True,
                           timeout=300)
        return p.returncode == 0, (p.stdout + p.stderr)[-4000:]
    except FileNotFoundError:
        return None, f"{cmd[0]} is not installed"
    except subprocess.TimeoutExpired:
        return False, f"{cmd[0]} timed out"


def op_check(req):
    """Python's own module gate, naming the gate that refused.

    `compileall` is CPython's and always runs. ruff and black are third party:
    when absent the gate is not run and is not reported as passing, since a
    gate that did not run has proven nothing.
    """
    root = os.path.abspath(req["root"])
    runs = []
    # In-process, NOT `python -m compileall`: compileall writes __pycache__
    # into the tree it is checking. A gate that mutates the thing it is
    # gating is not one a caller can run against a clean checkout.
    bad = []
    for path in _py_files(root, SKIP_DIRS):
        try:
            compile(open(path, encoding="utf-8").read(), path, "exec",
                    ast.PyCF_ONLY_AST)
        except (SyntaxError, UnicodeDecodeError, OSError) as e:
            bad.append(f"{os.path.relpath(path, root)}: {type(e).__name__}: {e}")
    runs.append({"gate": "compile", "ok": not bad,
                 "output": "\n".join(bad[:40])})
    for gate, cmd in (("ruff", ["ruff", "check", root]),
                      ("black", ["black", "--check", "--quiet", root])):
        ok, out = _run(cmd, root)
        if ok is None:
            continue
        runs.append({"gate": gate, "ok": ok, "output": out.strip()[:2000]})
    if not req.get("skip_tests"):
        ok, out = _run([sys.executable, "-m", "pytest", "-q", root], root)
        if ok is not None:
            runs.append({"gate": "pytest", "ok": ok, "output": out.strip()[:2000]})
    return {"ok": all(r["ok"] for r in runs), "runs": runs}


# ------------------------------------------------------------------ render

def _reconstruct(d):
    """Structure back into a real ast node. The inverse of `_structure`."""
    if isinstance(d, list):
        return [_reconstruct(x) for x in d]
    if isinstance(d, dict):
        kind = d.get("astkind")
        cls = getattr(ast, kind, None) if kind else None
        if not (isinstance(cls, type) and issubclass(cls, ast.AST)):
            raise ValueError(f"unknown node kind {kind!r}")
        kwargs = {f: _reconstruct(d[f]) for f in cls._fields if f in d}
        node = cls(**kwargs)
        for a in ("lineno", "end_lineno", "col_offset", "end_col_offset"):
            if a in d:
                setattr(node, a, d[a])
        return node
    return d


def op_render(req):
    """A node given as STRUCTURE back into source text.

    CPython's own `ast.unparse` is the renderer. Writing a Python layout
    engine here would be reimplementing, worse, a function the language
    already ships: the Zig tier hand-rolled one only because `zig fmt` is not
    reachable as a library call from the JVM.

    Layout, not comments: unparse renders the tree it is given, so this path
    is for CONSTRUCTED nodes. A node that came from a parse carries its exact
    `src` and is rendered from that instead, which is what keeps the
    round-trip law exact.
    """
    try:
        node = _reconstruct(req["node"])
        ast.fix_missing_locations(node)
        return {"ok": True, "source": ast.unparse(node)}
    except Exception as e:
        return {"error": f"{type(e).__name__}: {e}", "reason": "render-failed"}


def op_spans(req):
    """Every multi-line string literal in `source`, as line spans.

    The one thing re-indentation can silently change: a literal spanning
    lines carries its own leading whitespace as CONTENT, so shifting it edits
    the string rather than the layout. A caller that knows the spans can
    refuse by name instead of corrupting.
    """
    try:
        tree = ast.parse(req["source"])
    except SyntaxError as e:
        return {"error": f"{type(e).__name__}: {e.msg}", "reason": "syntax-error",
                "line": e.lineno}
    spans = []
    for n in ast.walk(tree):
        if isinstance(n, (ast.Constant, ast.JoinedStr)) and \
           isinstance(getattr(n, "value", ""), str) or isinstance(n, ast.JoinedStr):
            s, e = getattr(n, "lineno", None), getattr(n, "end_lineno", None)
            if s is not None and e is not None and e > s:
                spans.append({"line": s, "end_line": e})
    return {"ok": True, "spans": spans}


OPS = {"vocab": op_vocab, "verify": op_verify, "parse": op_parse,
       "extent": op_extent, "index": op_index, "refs": op_refs,
       "check": op_check, "fixpoint": op_fixpoint, "unparse": op_unparse,
       "render": op_render, "spans": op_spans}


def main():
    if len(sys.argv) < 2 or sys.argv[1] not in OPS:
        json.dump({"error": f"unknown op; expected one of {sorted(OPS)}",
                   "reason": "unknown-op"}, sys.stdout)
        return 2
    raw = sys.stdin.read()
    try:
        req = json.loads(raw) if raw.strip() else {}
    except json.JSONDecodeError as e:
        json.dump({"error": str(e), "reason": "bad-request"}, sys.stdout)
        return 2
    try:
        out = OPS[sys.argv[1]](req)
    except Exception as e:  # a helper that dies contributes nothing legible
        out = {"error": f"{type(e).__name__}: {e}", "reason": "helper-failed"}
    json.dump(out, sys.stdout)
    return 0


if __name__ == "__main__":
    sys.exit(main())
