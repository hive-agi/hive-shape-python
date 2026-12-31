;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.refs
  "Every site of one declaration's name across a module, as a RefsAnswer.

   What a rename is planned from. Each site is an END-EXCLUSIVE column range
   on one line, so `[col, end-col)` slices exactly the identifier and a rename
   splices that range verbatim.

   ## Scope-aware, and graded per site

   Python's TYPES need the program run; its BINDINGS do not. So this answers
   what the binding rules say: a name shadowed by a parameter, a comprehension
   variable or a class attribute is not a site of the module declaration that
   merely shares its spelling, and it is graded accordingly.

   The rule that costs a naive resolver most is that a CLASS scope is not in
   the lookup chain of a scope nested inside it. A method body's bare `x`
   reaches straight past `class C: x = 1` to the module, so a resolver that
   walks parents naively grades a real call site as shadowed and the rename
   then silently skips it.

   What stays a guess is stated as one: an attribute on a receiver whose type
   is not knowable without running the program grades 0.5, never 1.0.

   ## Nothing lexical is dropped

   The answer is the same SUPERSET a purely lexical scan produced, with
   `:confidence` added -- an optional key on hive-shape's RefSite. A caller
   that ignores the grade behaves exactly as it did before; a renamer
   thresholds, and a human reads what falls below. Grading adds information
   and removes none, which is what makes it safe for a consumer that has not
   learned to read it yet.

   An `import` statement that names the declaration is a site, at full
   confidence. A rename that rewrites every use and leaves the import behind
   produces a module that no longer resolves.

   The `:def` site is resolved, not guessed. A module holding two declarations
   of the same name yields exactly one definition -- the one the id's
   container chain names -- because a rename that cannot tell the definition
   from a use renames the wrong thing first."
  (:require [hive-shape-python.bridge :as bridge]
            [hive-shape-python.promote :as promote]
            [malli.core :as m]))

(defn refs
  "Every site of the declaration `id` under `root`.

   -> RefsAnswer | {:error ... :reason ...}. `id` is the address `index`
   minted, `module/Outer.method`, so the two entries agree by construction
   rather than by a caller re-deriving one from the other."
  [root id opts]
  (let [a (bridge/ask :refs (cond-> {:root root :id id}
                              (:probe? opts) (assoc :probe true)))]
    (if (bridge/failed? a) a (promote/refs-answer a))))

(m/=> refs [:=> [:cat :string :string [:maybe :map]] :map])
