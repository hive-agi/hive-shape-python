;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.rewrite
  "A Python snippet with placeholders -> form data with HOLES.

   The pattern half of a structural rewrite. The matching itself is
   hive-shape's and language-neutral: `hive-shape.lang.unify` walks the tier's
   form data, binds `?x` holes and substitutes a template. This namespace only
   says which identifiers in a Python snippet are holes.

   ## The spelling, and why it is this one

   A hole is an identifier of the form `_NAME`: a leading underscore followed
   by an upper-case letter. `?x` cannot be written, because a snippet must
   PARSE as Python before its identifiers can be found, and `?` is not a
   Python identifier character. `_NAME` parses, is legal everywhere an
   identifier is, and does not collide with `_`, `__dunder__` or the
   conventional private `_lower` names.

       (pattern \"_F(_X)\" {})   ->  a Call whose func and first arg are holes

   ## Binding positions

   A hole binds wherever a `Name` node stands: expressions, targets,
   decorators, base classes, default values. It does NOT bind a declaration's
   own name or a parameter's name, because those are plain strings in
   CPython's AST rather than `Name` nodes. Stated because the Go tier has the
   same limit and does not say so, which leaves a caller to discover it."
  (:require [clojure.string :as str]
            [clojure.walk :as walk]
            [hive-shape-python.parse :as parse]
            [hive-shape.lang.unify :as unify]
            [malli.core :as m]))

(def ^:private hole-pattern
  "An identifier that stands for a hole: `_` then an upper-case letter."
  #"^_[A-Z][A-Za-z0-9_]*$")

(defn hole-name?
  "True when the identifier `s` spells a hole."
  [s]
  (boolean (and (string? s) (re-matches hole-pattern s))))

(defn- ->hole
  "The unify hole an identifier names: `_X` -> `?x`."
  [s]
  (symbol (str "?" (str/lower-case (subs s 1)))))

(defn holeify
  "Replace every `Name` node whose identifier spells a hole with that hole.

   Bottom-up, so a hole nested inside another node is replaced before the
   node holding it is visited."
  [structure]
  (walk/postwalk
   (fn [x]
     (if (and (map? x) (= "Name" (:astkind x)) (hole-name? (:id x)))
       (->hole (:id x))
       x))
   structure))

(defn- role-of
  "What the snippet was read as: a declaration, a statement, or an expression."
  [seg]
  (cond
    (#{:FunctionDef :AsyncFunctionDef :ClassDef} (:py/kind seg)) :decl
    (= :Expr (:py/kind seg)) :expr
    :else :stmt))

(defn pattern
  "Read `snippet` as this tier's form data with holes. -> PatternAnswer.

   `{:node ... :role :expr|:stmt|:decl :holes #{:x}}`, or a map carrying
   `:error`. An expression snippet answers the expression itself rather than
   the `Expr` statement wrapping it, because that is what a caller matching
   against a sub-expression means by it."
  [snippet opts]
  (let [module (parse/parse snippet (select-keys opts [:depth]))]
    (cond
      (:error module) module

      (not= 1 (count (:decls module)))
      {:error (str "a pattern is one declaration, statement or expression; "
                   "this snippet parsed to " (count (:decls module)))
       :reason :not-one-form}

      :else
      (let [seg (first (:decls module))
            role (role-of seg)
            structure (:py/node seg)
            structure (if (= :expr role) (:value structure) structure)
            node (holeify structure)]
        {:node node
         :role role
         :holes (unify/holes node)}))))

(m/=> hole-name? [:=> [:cat :any] :boolean])
(m/=> holeify [:=> [:cat :any] :any])
(m/=> pattern [:=> [:cat :string [:maybe :map]] :map])
