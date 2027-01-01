# hive-shape-python

<!-- hive-badges -->

[![Clojars Project](https://img.shields.io/clojars/v/io.github.hive-agi/hive-shape-python.svg)](https://clojars.org/io.github.hive-agi/hive-shape-python)
[![cljdoc](https://cljdoc.org/badge/io.github.hive-agi/hive-shape-python)](https://cljdoc.org/d/io.github.hive-agi/hive-shape-python/CURRENT)
[![CI](https://github.com/hive-agi/hive-shape-python/actions/workflows/staging-gate.yml/badge.svg)](https://github.com/hive-agi/hive-shape-python/actions/workflows/staging-gate.yml)
[![License: MIT + No Capture License 1.1](https://img.shields.io/badge/License-MITNC--1.1-blue.svg)](https://github.com/the-shop/mitnc/blob/v1.1/LICENSE)

<!-- /hive-badges -->

The Python half of the shape substrate: **Python as data**.

A `LangTier` for [hive-shape](https://github.com/hive-agi/hive-shape),
`:python` (py, pyi). Mounted, it lets hive-carto read, check and edit Python
by file and line. Indexing Python into carto does not work yet, and neither
does anything that needs the index (see Status).

    hive.shape.python  ->  hive.shape  ->  (hive.carto)

Leaf lib: depends DOWN on hive-shape, never on hive-carto. Carto reaches this
tier through hive-shape's registry.

## Install

```clojure
io.github.hive-agi/hive-shape-python {:mvn/version "0.2.1"}
```

## Status

`:experimental`, and mounted in the live hive runtime. Measured there on
2026-12-22 at `b15b5a5` with CPython 3.15.3, on a copy of a 10-file project
(3322 lines: one large module, its tests, and the standard library's
`wsgiref` package):

| Through the live carto | |
|---|---|
| Index (`auto`, `scan-polyglot`) | **does not work**: carto drops all 352 rows, because `index` labels them `class` / `function` and carto knows `Class` / `Function` / `Method` |
| search, definition, callers, callees, impact, `rename-symbol` | nothing to answer from until the index works |
| `read-form`, by file and line | works, members and decorators included, 0.1 s to 0.3 s |
| `write-form`, `delete-form`, by file and line | work on top-level declarations; a class member is refused |
| The same verbs, and `insert-form`, by name | refused, `no-such-declaration`; `insert-form` has no other address |
| `find-replace` | works; an edit that breaks the syntax is rolled back |
| `ensure-require` | works for a dotted module, with two defects (Stated limits) |
| `rewrite` | does not work: matches line 1 of a declaration only, and then renders the old text |
| `structural-grep`, `carto_refs`, `ns-dag`, detectors | do not read Python |

| The tier itself | |
|---|---|
| Index, called directly | 352 declarations, 2244 edges, 0 errors, 0.3 s to 2.2 s on a busy host |
| Round trip | the segments `parse` answers join back byte-exact for 97 of 98 files (this project and six standard library packages); the last one was not compared |
| Vocabulary | 132 `ast` classes, 77 of them positioned, the same classes on 3.14 and 3.15 |
| TCK | the suite asserts every hive-shape law at all three rungs with **0 skipped**; the staging gate is green at `b15b5a5` on CPython 3.14 |

The suite was not run on CPython 3.15 for this table. 3.15 adds the field
`is_lazy` to `Import` and `ImportFrom`.

<!-- ANALYZER-RESULT: replace this paragraph when feat/analyzer-315 lands. -->
**In progress**, not in these numbers: Python 3.15 syntax, confirmed
cross-module edges and receiver types, on branch `feat/analyzer-315`
.

## Four ways Python is not Go or Zig

**The extent is exact.** CPython reports `lineno`/`end_lineno` on all 77
positioned node classes, so a declaration's extent is a measurement rather
than an inference over formatter-clean source, and it grows over the
decorator list.

**There is no canonical formatter, so the oracle is the parser.** `:formatter`
is nil: black and ruff are third-party tools Python does not own. The render
law is AST fixpoint (two sources whose `ast.dump` agree mean the same
program), which is about meaning rather than layout. black and ruff get their
say in `:check`, when they are installed.

**Indentation is syntax, so an edit is a re-indent, not a splice.** A shift
that would move a multi-line string literal is refused by name, because such a
literal carries its leading whitespace as content.

**References follow Python's binding rules, and each one is graded.** `refs`
knows scopes, imports and annotated receivers. It still answers every place
that spells the name, with a `:confidence`: 1.0 when the binding rules reach
the declaration, 0.5 for an attribute on an unknown receiver, 0.1 when it is
provably something else. A caller must choose a threshold. For
`wsgiref.headers/Headers.get` that is 4 sites at 1.0, 35 at 0.5 and 17 at 0.1.

## The bridge

A port with two adapters:

    IAstHost
      subprocess     python3 + the packaged helper. Stdlib only, no extra
                     dependency, always available. The default.
      libpython-clj  in-process CPython. Optional, on its own source root,
                     reachable only through the :libpython alias.

Both are held to `hive-shape-python.bridge.conformance`, so substitutability
is measured rather than asserted. `HIVE_PYTHON` names another interpreter.

## Use

    clojure -M:test                # the suite
    clojure -M:test:libpython      # and the in-process adapter too

    (require '[hive-shape.lang.registry :as tiers]
             '[hive-shape-python.descriptor :as d])
    (tiers/register! d/descriptor)

Or mount the `hive.shape.python` IAddon and let the host do it. The addon
manifest (`resources/META-INF/hive-addons/hive-shape-python.edn`) is found on
the classpath.

Through carto, address a declaration by its file and the line it starts on
(the first decorator, when it has one):

    carto read-form   file=/abs/util.py target-line=29
    carto write-form  file=/abs/util.py target-line=29 new-body="def ..."

## Stated limits

Each has a card with a reproduction; the tags are the card titles.

- **A line inside a declaration edits the whole declaration.** `delete-form`
  with a body line deletes the function around it and answers ok. Pass the
  start line, and preview first (hive-carto, CARTO-FOREIGN-BODY-LINE).
- **Class members read, but do not edit, by line.** Carto parses the member's
  text alone, which Python rejects (hive-carto, CARTO-FOREIGN-MEMBER-PARSE).
- **Names do not resolve.** `parse` does not answer the `:name` and `:line`
  carto looks up (PY-BARE-NAME).
- **An import is written without a check.** Give `ensure-require` the bare
  dotted module, `os.path`; the text `import os.path` produces a file that
  does not compile (PY-IMPORTS-UNVERIFIED). In a module without imports the
  new line goes above the docstring (PY-IMPORTS-DOCSTRING).
- **`check` is strict about the machine it runs on.** A missing pytest, or a
  project without tests, fails the gate (PY-CHECK-PYTEST); ruff findings older
  than the edit fail it too (PY-CHECK-RUFF-BASELINE).
- **One file with `{**d for d in ds}` (new in 3.15) makes `index` fail for the
  whole project.** Fixed on `feat/analyzer-315`, not on staging.
- **Index edges.** A call in a method is also reported for its class
  (PY-NESTED-CALL-DUP). A name imported inside a function stays unresolved
  (PY-LOCAL-IMPORT-EDGE). An import is not confirmed against the module it
  names. There are no `imports` edges.
- **`.pyi` files are claimed but not indexed** (PY-PYI-UNINDEXED).
- **Rewrite holes are spelled `_X`,** not `__x` as carto documents
  (PY-REWRITE-HOLE-SPELLING); see also PY-REWRITE-POSITIONS and
  PY-REWRITE-STALE-SRC.
- **A git-ignored directory is not scanned,** and carto does not say so
  (hive-carto, CARTO-POLYGLOT-IGNORED-SILENT).
- **One python process per call,** about 0.1 s each; nothing is cached.

## Regenerating the vocabulary

    python3 dev/pyast/census.py <roots>

Reports the DERIVED universe (which scopes the work) and the corpus census
(which ranks it), both, never one alone. A new CPython release shows up as a
new uncovered kind rather than as silence.

## License

[MIT + No Capture License 1.1](LICENSE) (`LicenseRef-MITNC-1.1`). Source-available,
not OSI open source.
