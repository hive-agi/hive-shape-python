;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.descriptor
  "What hive-shape-python can do for Python, published as a VALUE.

   Requires no other namespace of this library, registers nothing, calls
   nothing at load. Reading it costs a var deref.

   Entry points are SYMBOLS, not vars: a var would load the namespace it
   points at. The consumer resolves them itself, at call time."
  (:require [hive-shape.lang.schema :as ls]))

(def descriptor
  "hive-shape-python's tier, as data.

   `:formatter` is NIL, and that is a statement about Python rather than a gap
   in this tier. Go has gofmt and Zig has `zig fmt`; Python ships no canonical
   formatter, and black and ruff are third-party tools a project chooses.
   Naming one here would claim the language owns a format it does not own. The
   oracle is CPython's own PARSER instead, and the law rendering is verified
   against is AST fixpoint (two sources that dump alike mean the same program)
   rather than formatter idempotence. black and ruff get their say in
   `:check`, as module gates, named when they refuse and never reported as
   passing when they are not installed.

   `:comment` names no `:block`. Python's tokenizer knows only `#`. A
   triple-quoted string is an expression that happens to be discarded, not a
   comment, and a tier that spelled it as one would licence a caller to delete
   a docstring as though it were a remark.

   `:extent` is EXACT, not an approximation over formatted source: CPython
   reports `lineno` and `end_lineno` for every declaration, and this tier
   grows the extent up over the decorator list, so replacing a declaration
   replaces the decorators that belong to it.

   `:parse` is the inverse of `:render` and is CONDITIONAL on an interpreter
   being reachable. It is named UNCONDITIONALLY even so, because a descriptor
   states a capability rather than a machine's current ability to exercise it;
   `hive-shape-python.bridge/available?` is the runtime probe.

   `:index` walks a module's declarations and relations, addressing each by an
   id that carries its container chain. `:refs` answers every SITE of one such
   id, lexically, with end-exclusive column ranges a rename splices.

   `:imports` edits the file's dependency header. Unlike Zig, where an import
   is an ordinary const declaration, Python has two real statement forms and
   both name a dotted module.

   `:evidence` states what a declaration's TYPES and BODY are: `:contract`
   answers a def's ANNOTATIONS as one malli function schema, and nil for an
   unannotated def, because a dynamically typed program states no type
   there; `:lower` answers the body in hive-shape's kernel surface. Both read
   the `:py/node` a parse answer carries. Neither judges provability;
   `hive-shape.lang.evidence` derives `provable?` and `lift` from the pair."
  {:language   :python
   :extensions #{"py" "pyi"}
   :comment    {:line "#"}
   :render     {:file 'hive-shape-python.render/render-file
                :node 'hive-shape-python.render/render}
   :extent     'hive-shape-python.edit/decl-extent
   :edit       {:replace-decl      'hive-shape-python.edit/replace-decl
                :replace-decl-with 'hive-shape-python.edit/replace-decl-with
                :insert-decl-after 'hive-shape-python.edit/insert-decl-after
                :delete-decl       'hive-shape-python.edit/delete-decl}
   :verify     'hive-shape-python.edit/verify
   :validate   'hive-shape-python.schema/node?
   :formatter  nil
   :parse      'hive-shape-python.parse/parse
   :index      'hive-shape-python.index/index-module
   :refs       'hive-shape-python.refs/refs
   :check      'hive-shape-python.edit/check-module
   :pattern    'hive-shape-python.rewrite/pattern
   :imports    'hive-shape-python.imports/edit-imports
   :evidence   {:contract 'hive-shape-python.evidence/contract
                :lower    'hive-shape-python.evidence/lower}})

(defn valid-descriptor?
  "True iff `d` conforms to hive-shape's LangTier.

   The schema is hive-shape's, not this library's: a tier carrying its own
   copy could drift from the registry that admits it."
  [d]
  (ls/valid-tier? d))

(defn entry-symbols
  "Every symbol `d` names, in one flat vector. Pure.

   Delegates to hive-shape.lang.schema/entry-symbols, so an entry point added
   to LangTier is enumerated here without editing this fn."
  [d]
  (ls/entry-symbols d))
