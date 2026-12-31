;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.evidence
  "What a Python declaration STATES about its own types and its own body.

   The two primitives hive-shape's `LangTier` asks an `:evidence` entry for,
   and no judgement beyond them. `contract` answers a def's ANNOTATIONS as ONE
   malli function schema; `lower` answers its BODY in the Clojure-shaped
   kernel surface. Whether either is inside the kernel fragment is
   `hive-shape.lang.evidence`'s question, decided by the kernel's vocabulary
   rather than by Python's.

   Pure and total. Both read `:py/node`, the CPython `ast` a `parse` answer
   already carries, so neither shells out and neither re-parses.

   ## What this tier will not invent

   Python states a type only where a programmer wrote an annotation. A def
   missing ANY parameter annotation or its return annotation therefore has no
   contract at all and `contract` answers nil, never `[:=> [:cat :any :any]
   :any]`: `:any` generates nothing and catches nothing, so a signature made
   of it reads as total while proving strictly less than silence. Where a
   spelling exists but this tier cannot map it, the slot becomes `:any` AND
   the spelling is named in `:unmapped`, which is the same refusal made
   visible to the consumer.

   ## The declarations that have no contract

   Only a plain `FunctionDef` has one. An `AsyncFunctionDef` answers a
   coroutine rather than its annotated type, so its annotations do not
   describe what calling it returns, and a class or an assignment is not a
   function at all.

   A `self` or `cls` receiver, `*args`, `**kwargs`, a keyword-only or
   positional-only parameter and a defaulted parameter each answer nil, and
   `lower` refuses the same declarations with `:parameter-form`. One
   `[:=> [:cat p ...] ret]` over positional parameters cannot spell any of
   them, and an arity that quietly counted the receiver would disagree with
   the lowering it is checked against. A stated limit of v1, not a claim
   about the declaration."
  (:require [clojure.string :as str]
            [malli.core :as m]))

;; =============================================================================
;; Annotation spellings, as data
;; =============================================================================

(def scalar-spellings
  "Python's built-in type names -> the malli scalar each one means.

   Four, because four is what the kernel carries. `float` is `:double`
   because a CPython float IS a C double, and `bool` is `:boolean` even
   though Python's bool is a subclass of int: the annotation says which of
   the two the author meant."
  {"int"   :int
   "bool"  :boolean
   "float" :double
   "str"   :string})

(def container-spellings
  "The generic type NAMES this tier maps, as the head of a `NAME[...]`
   subscript -> the malli container head each one means.

   `List`, `Tuple` and `Optional` are `typing`'s spellings of `list`, `tuple`
   and `T | None`. They are still current code and mean exactly what the
   lower-case forms mean, so mapping only one of each pair would report the
   same type as unmapped depending on which decade the file was written in."
  {"list"     :vector
   "List"     :vector
   "Optional" :maybe
   "tuple"    :tuple
   "Tuple"    :tuple})

(defn spell
  "An annotation node as the source text it was written as. Pure and total.

   Exists so `:unmapped` can NAME what was lost. A node this fn does not know
   answers its own CPython class name, which still identifies it; answering
   nil would put an unnameable hole in a vector whose whole purpose is to be
   read by a human."
  [node]
  (cond
    (nil? node) "None"
    (not (map? node)) (str node)
    :else
    (case (:astkind node)
      "Name"      (str (:id node))
      "Constant"  (let [v (:value node)] (if (nil? v) "None" (pr-str v)))
      "Attribute" (str (spell (:value node)) "." (:attr node))
      "Subscript" (str (spell (:value node)) "[" (spell (:slice node)) "]")
      "Tuple"     (str/join ", " (map spell (:elts node)))
      "BinOp"     (if (= "BitOr" (:astkind (:op node)))
                    (str (spell (:left node)) " | " (spell (:right node)))
                    (str (:astkind node)))
      (str (or (:astkind node) (pr-str node))))))

(defn annotation-schema
  "One Python annotation node -> `{:schema s :unmapped [spelling ...]}`.

   Pure and total: every node answers a schema. A spelling outside
   `scalar-spellings` and `container-spellings` becomes `:any` and is named,
   at whatever depth it sits, so `list[Widget]` answers `[:vector :any]` with
   `Widget` named rather than pretending the element type is known."
  [node]
  (let [unknown {:schema :any :unmapped [(spell node)]}
        wrap (fn [head inner]
               (let [{:keys [schema unmapped]} (annotation-schema inner)]
                 {:schema [head schema] :unmapped unmapped}))]
    (cond
      (not (map? node)) unknown

      (= "Name" (:astkind node))
      (if-let [s (scalar-spellings (:id node))]
        {:schema s :unmapped []}
        unknown)

      (= "Subscript" (:astkind node))
      (case (container-spellings (spell (:value node)))
        :vector (wrap :vector (:slice node))
        :maybe  (wrap :maybe (:slice node))
        :tuple  (let [slice (:slice node)
                      elts (if (= "Tuple" (:astkind slice)) (:elts slice) [slice])
                      parts (mapv annotation-schema elts)]
                  {:schema   (into [:tuple] (map :schema) parts)
                   :unmapped (into [] (mapcat :unmapped) parts)})
        unknown)

      (and (= "BinOp" (:astkind node)) (= "BitOr" (:astkind (:op node))))
      (let [none? (fn [x] (and (map? x) (= "Constant" (:astkind x)) (nil? (:value x))))]
        (cond
          (none? (:right node)) (wrap :maybe (:left node))
          (none? (:left node))  (wrap :maybe (:right node))
          :else unknown))

      :else unknown)))

;; =============================================================================
;; The declaration shapes this tier can spell
;; =============================================================================

(defn function-def?
  "True iff `node` is a plain `def`. An `AsyncFunctionDef` is not one: it
   answers a coroutine, so its annotations do not describe its call."
  [node]
  (and (map? node) (= "FunctionDef" (:astkind node))))

(defn positional-parameters?
  "True iff `node`'s parameter list is exactly a positional list one
   `[:cat p ...]` can spell: no `self`/`cls` receiver, no `*args`, no
   `**kwargs`, no keyword-only or positional-only parameter, no default."
  [node]
  (let [{:keys [posonlyargs args vararg kwonlyargs kwarg defaults]} (:args node)]
    (and (empty? posonlyargs) (nil? vararg) (empty? kwonlyargs) (nil? kwarg)
         (empty? defaults)
         (not (contains? #{"self" "cls"} (:arg (first args)))))))

(defn contract
  "The def's ANNOTATIONS as ONE malli function schema, or nil.

   nil when `decl` is not a plain `def`, when its parameter list is one
   `positional-parameters?` refuses, or when any parameter or the return
   carries no annotation. That last case is the honest answer for a
   dynamically typed language: the program states no types there, and a
   contract of `:any` would claim one.

   `int` -> `:int`, `bool` -> `:boolean`, `float` -> `:double`,
   `str` -> `:string`; `list[T]` and `List[T]` -> `[:vector T]`;
   `Optional[T]` and `T | None` -> `[:maybe T]`; `tuple[A, B]` -> `[:tuple A
   B]`. Anything else is `:any` and is named in `:unmapped`."
  ([decl] (contract decl nil))
  ([decl _opts]
   (let [node (:py/node decl)]
     (when (and (function-def? node) (positional-parameters? node))
       (let [args (:args (:args node))
             ret (:returns node)]
         (when (and (some? ret) (every? #(some? (:annotation %)) args))
           (let [parts (conj (mapv #(annotation-schema (:annotation %)) args)
                             (annotation-schema ret))]
             {:schema   [:=> (into [:cat] (map :schema) (pop parts)) (:schema (peek parts))]
              :unmapped (into [] (mapcat :unmapped) parts)
              :arity    (count args)})))))))

;; =============================================================================
;; The body, in the kernel surface
;; =============================================================================

(def binary-heads
  "CPython's `operator` classes -> the kernel head each lowers to.

   `Div` lowers to `/` although the kernel refuses `/` as `:ratio-division`.
   Emitting the operator the source wrote and letting the substrate name its
   own refusal is the division of labour the `:evidence` entry rests on: the
   tier states facts, hive-shape judges them."
  '{"Add" +, "Sub" -, "Mult" *, "FloorDiv" quot, "Mod" rem, "Div" /})

(def comparison-heads
  "CPython's `cmpop` classes -> the kernel head each lowers to.

   `>` and `>=` are emitted as written; the substrate normalises them by
   swapping operands. `!=` is emitted too and the substrate refuses it as
   `:inequality`. Neither is decided here."
  '{"Lt" <, "LtE" <=, "Gt" >, "GtE" >=, "Eq" ==, "NotEq" !=})

(defn- refuse
  "A lowering refusal naming the construct that stopped it, and what it saw."
  [construct node]
  (cond-> {:error :unsupported-construct :construct construct}
    (some? node) (assoc :saw (spell node))))

(defn- construct-key
  "A CPython node class as the keyword `:construct` names it: `BoolOp` ->
   `:bool-op`."
  [astkind]
  (if (string? astkind)
    (keyword (str/lower-case (str/replace astkind #"(?<=[a-zA-Z0-9])(?=[A-Z])" "-")))
    :unknown-node))

(declare expression)

(defn- children
  "`head` applied to every lowered child, or the FIRST child's refusal.

   Never a partial form: a body with one construct outside the fragment is
   refused whole, because a form missing a subexpression is a different
   program and the kernel would happily accept it."
  [head nodes self]
  (let [lowered (reduce (fn [acc n]
                          (let [r (expression n self)]
                            (if (:error r) (reduced r) (conj acc (:form r)))))
                        []
                        nodes)]
    (if (map? lowered) lowered {:form (apply list head lowered)})))

(defn- expression
  "One Python expression node as `{:form ...}`, or a refusal. Pure."
  [node self]
  (if-not (map? node)
    (refuse :non-node nil)
    (case (:astkind node)
      "Name" {:form (symbol (:id node))}

      "Constant"
      (let [v (:value node)]
        (cond
          (boolean? v) {:form v}
          (integer? v) {:form (long v)}
          :else (refuse (if (nil? v) :none-literal :non-integer-literal) node)))

      "BinOp"
      (if-let [h (binary-heads (:astkind (:op node)))]
        (children h [(:left node) (:right node)] self)
        (refuse :unsupported-operator node))

      "Compare"
      (let [ops (:ops node)
            cs (:comparators node)]
        (if (and (= 1 (count ops)) (= 1 (count cs)))
          (if-let [h (comparison-heads (:astkind (first ops)))]
            (children h [(:left node) (first cs)] self)
            (refuse :unsupported-comparison node))
          (refuse :chained-comparison node)))

      "IfExp"
      (children 'if [(:test node) (:body node) (:orelse node)] self)

      "Call"
      (let [f (:func node)]
        (if (and (map? f) (= "Name" (:astkind f)) (= self (:id f))
                 (empty? (:keywords node))
                 (not-any? #(= "Starred" (:astkind %)) (:args node)))
          (children (symbol self) (:args node) self)
          (refuse :foreign-call node)))

      (refuse (construct-key (:astkind node)) node))))

(defn- returned
  "The expression a `return` statement answers, or nil. A bare `return` has
   none, and answering nil for it is what makes it refusable below."
  [stmt]
  (when (and (map? stmt) (= "Return" (:astkind stmt))) (:value stmt)))

(defn- sole-return
  "The expression the single `return` in statement list `stmts` answers, or
   nil when `stmts` is not exactly one returning statement."
  [stmts]
  (when (= 1 (count stmts)) (returned (first stmts))))

(defn- body-form
  "A def's statement list as ONE kernel-surface form, or a refusal.

   Three shapes and no others: a lone `return`; an `if` whose branch returns
   followed by a `return`; an `if`/`else` where both branches return. A
   docstring, an assignment, a loop or a second statement is outside the
   fragment and is refused by name."
  [stmts self]
  (let [[a b] stmts
        n (count stmts)
        if? (fn [s] (and (map? s) (= "If" (:astkind s))))]
    (cond
      (zero? n) (refuse :empty-body nil)

      (and (= 1 n) (returned a)) (expression (returned a) self)

      (and (= 2 n) (if? a) (empty? (:orelse a)) (sole-return (:body a)) (returned b))
      (children 'if [(:test a) (sole-return (:body a)) (returned b)] self)

      (and (= 1 n) (if? a) (sole-return (:body a)) (sole-return (:orelse a)))
      (children 'if [(:test a) (sole-return (:body a)) (sole-return (:orelse a))] self)

      :else (refuse (construct-key (:astkind a)) a))))

(defn lower
  "The def's BODY in the Clojure-shaped kernel surface, or a refusal.

   `{:name sym :params [syms] :body form}` over the def's own parameter
   names, so `def add(a, b): return a + b` lowers to `(+ a b)` and a call of
   the def's own name lowers to recursion.

   `{:error :unsupported-construct :construct kw :saw text}` for everything
   else: a body that is not one of the three returning shapes, an operator
   outside `binary-heads`, a chained comparison, a call of anything but
   itself, a non-integer literal, a `self`/`cls` or starred parameter list, a
   declaration that is not a plain `def`. Never a partial form."
  ([decl] (lower decl nil))
  ([decl _opts]
   (let [node (:py/node decl)]
     (cond
       (not (function-def? node))
       (refuse :not-a-function (when (map? node) node))

       (not (positional-parameters? node))
       (refuse :parameter-form node)

       :else
       (let [self (:name node)
             r (body-form (:body node) self)]
         (if (:error r)
           r
           {:name   (symbol self)
            :params (mapv (comp symbol :arg) (:args (:args node)))
            :body   (:form r)}))))))

(m/=> spell [:=> [:cat :any] :string])
(m/=> annotation-schema [:=> [:cat :any] [:map [:schema :any] [:unmapped [:vector :string]]]])
(m/=> function-def? [:=> [:cat :any] :boolean])
(m/=> positional-parameters? [:=> [:cat :any] :boolean])
(m/=> contract [:function
                [:=> [:cat :any] [:maybe :map]]
                [:=> [:cat :any [:maybe :map]] [:maybe :map]]])
(m/=> lower [:function
             [:=> [:cat :any] :map]
             [:=> [:cat :any [:maybe :map]] :map]])
