;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.render
  "Form data back into Python source text.

   ## Two paths, and the rule that picks one

   A node that came from a parse carries `:py/src`, the exact bytes it was
   read from, and renders AS those bytes. That is what makes the round-trip
   byte-exact and what keeps comments, blank lines and the author's own layout
   alive through an edit that did not touch them.

   A node whose structure changed renders through CPython's own `ast.unparse`.
   Writing a Python layout engine here would be reimplementing, worse, a
   function the language already ships. The Zig tier hand-rolled one only
   because `zig fmt` is not reachable as a library call from the JVM; CPython's
   is, so this tier does not own that code and cannot be wrong about it.

   `touch` is how a caller says the structure changed. Editing `:py/node`
   while leaving `:py/src` in place would render the OLD text, so the two are
   never both authoritative: `:py/src` wins until it is explicitly dropped."
  (:require [clojure.string :as str]
            [hive-shape-python.bridge :as bridge]
            [hive-shape-python.schema :as s]
            [malli.core :as m]))

(defn touch
  "Drop `:py/src`, so the next render goes through the structure.

   The explicit move a caller makes after changing `:py/node`. Explicit
   because the alternative, guessing that a structure differs from its source,
   means re-parsing the source on every render to find out."
  [node]
  (dissoc node :py/src))

(defn truncated?
  "True when `structure` carries a node the parser cut short.

   A depth budget is legitimate; rendering what it cut is not. A `Return`
   whose value was dropped unparses to a bare `return`, which is a different
   program, so a truncated structure is refused rather than rendered."
  [structure]
  (boolean
   (some #(and (map? %) (:truncated %))
         (tree-seq coll? #(if (map? %) (vals %) (seq %)) structure))))

(defn render
  "One node -> its source text, or a map carrying `:error`.

   `:src` first, structure second, refusal last: a node with neither is not
   renderable, and saying so is better than answering an empty string that a
   splice would happily write."
  [node]
  (cond
    (not (s/node? node))
    {:error (str "not Python form data: " (pr-str (type node)))
     :reason :not-a-node}

    (string? (:py/src node))
    (:py/src node)

    (map? (:py/node node))
    (if (truncated? (:py/node node))
      {:error "this node was parsed under a depth budget and is incomplete"
       :reason :truncated}
      (let [a (bridge/ask :render {:node (:py/node node)})]
        (if (bridge/failed? a) a (:source a))))

    :else
    {:error "a node with neither :py/src nor :py/node cannot be rendered"
     :reason :empty-node}))

(defn- segment-text
  "One segment's text, newline-terminated when it is a rendered declaration.

   A parsed segment already ends in a newline because it was sliced with its
   terminator. A STRUCTURALLY rendered one does not, and concatenating it
   would fuse it onto whatever follows."
  [seg]
  (let [t (render seg)]
    (cond
      (not (string? t)) t
      (or (str/ends-with? t "\n") (= :gap (:py/segment seg))) t
      :else (str t "\n"))))

(defn render-file
  "A Module -> the whole file's source text.

   Concatenation, because `parse` accounted for every byte: declarations and
   the gaps between them, in order. A parser that dropped the gaps would need
   a layout engine here to put comments back, and would put them back wrong.

   Keys on the PRESENCE of `:py/segments`, not on a non-empty one. An empty
   Python file is legal and common (every package carries an empty
   `__init__.py`), it parses to a module with no segments, and it must render
   back as the empty string rather than as a refusal."
  [module]
  (if (contains? module :py/segments)
    (let [parts (map segment-text (:py/segments module))]
      (or (first (remove string? parts))
          (str/join "" parts)))
    (cond
      (s/node? module) (render module)
      :else {:error "not a Python module" :reason :not-a-module})))

(m/=> touch [:=> [:cat :map] :map])
(m/=> truncated? [:=> [:cat :any] :boolean])
(m/=> render [:=> [:cat :any] [:or :string :map]])
(m/=> render-file [:=> [:cat :any] [:or :string :map]])
