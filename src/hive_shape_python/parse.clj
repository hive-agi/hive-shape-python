;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.parse
  "Python source text -> form data. The inverse of `render`.

   Every byte of the input reaches the answer. A module is a sequence of
   SEGMENTS: each declaration, and the raw gap between them, in order. That is
   what makes `render . parse` the identity, and the identity is not a nicety:
   anything the parser drops is deleted by the next rewrite that passes
   through it.

   ## Depth is a budget, never a default

   The tree is unbounded by default because a Python module's AST is small,
   and a bounded default would make structural editing quietly lossy. A caller
   that wants a cheaper answer passes `:depth`, and every node the budget cuts
   is MARKED, so `render` refuses it instead of emitting a different program."
  (:require [hive-shape-python.bridge :as bridge]
            [hive-shape-python.promote :as promote]
            [malli.core :as m]))

(defn parse
  "Python source -> a Module, or a map carrying `:error`.

   opts: `:depth` bounds how deep each declaration's structure is carried.
   Absent means unbounded."
  ([source] (parse source {}))
  ([source {:keys [depth] :as _opts}]
   (if-not (string? source)
     {:error (str "parse wants source text, got " (pr-str (type source)))
      :reason :not-source}
     (let [a (bridge/ask :parse (cond-> {:source source} depth (assoc :depth depth)))]
       (if (bridge/failed? a) a (promote/module a))))))

(defn multiline-spans
  "The line span of every multi-line string literal in `source`.

   What the edit path needs to know before shifting a declaration's
   indentation: such a literal carries its own leading whitespace as CONTENT,
   so a shift edits the string rather than the layout."
  [source]
  (let [a (bridge/ask :spans {:source source})]
    (if (bridge/failed? a) a (vec (:spans a)))))

(defn fixpoint
  "`source`'s AST, dumped without positions.

   The oracle this tier verifies rendering against: two sources whose dumps
   agree mean the same program, whatever their layout. Python ships no
   canonical formatter, so meaning, not layout, is the only fixpoint available
   and it is the stronger of the two."
  [source]
  (let [a (bridge/ask :fixpoint {:source source})]
    (if (bridge/failed? a) a (:dump a))))

(m/=> parse [:function
             [:=> [:cat :any] :map]
             [:=> [:cat :any [:maybe :map]] :map]])
(m/=> multiline-spans [:=> [:cat :string] [:or [:vector :any] :map]])
(m/=> fixpoint [:=> [:cat :string] [:or :string :map]])
