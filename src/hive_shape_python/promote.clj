;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.promote
  "CPPB's Promote stage: where a helper answer becomes a domain value.

   The bridge COLLECTS: it hands back whatever CPython said, as plain JSON
   data with kebabed keys. Everything above the promote line works on the
   VALUE OBJECTS in `hive-shape-python.schema` and never on the wire map.
   One promotion, in one namespace, is what keeps a wire-format change from
   being a diff in nine callers.

   The concrete job here is small and worth naming: JSON has no keywords, so
   every enumerated value arrives as a string. `:rel`, `:kind`, `:language`
   and a node's class are enumerations in hive-shape's schemas and strings on
   the wire, and an answer that left them as strings fails
   `:index/conforms-to-index-answer` for a reason that reads like a missing
   field rather than a missing conversion.

   Pure. Nothing here shells out, and a promotion never throws: a malformed
   answer is passed through as the refusal it already is."
  (:require [hive-shape-python.schema :as s]
            [malli.core :as m]))

(defn failed?
  "True when `a` is a refusal rather than an answer."
  [a]
  (boolean (and (map? a) (:error a))))

(defn- kw
  "A wire string as a keyword, nil-safe. A value that is already a keyword is
   left alone, so promoting twice is the same as promoting once."
  [x]
  (cond
    (keyword? x) x
    (string? x) (keyword x)
    :else x))

(defn declaration
  "One `decl` segment as a Declaration."
  [{:keys [kind name line end-line col src node doc]}]
  (cond-> {:py/kind (kw kind)
           :py/segment :decl
           :py/name name
           :py/line line
           :py/end-line end-line
           :py/col (or col 0)
           :py/src src}
    node (assoc :py/node node)
    doc (assoc :py/doc doc)))

(defn gap
  "One `gap` segment: the bytes between two declarations, carried verbatim."
  [{:keys [src line end-line]}]
  {:py/kind s/gap-kind
   :py/segment :gap
   :py/src src
   :py/line line
   :py/end-line end-line})

(defn segment
  "Either kind of segment, dispatched on what the helper called it."
  [{:keys [segment] :as seg}]
  (if (= "gap" segment) (gap seg) (declaration seg)))

(defn module
  "A `parse` answer as a Module.

   `:decls` holds only the declarations, which is what a consumer reads;
   `:py/segments` holds every byte in order, which is what `render-file`
   concatenates. The two are views of one parse, never two parses."
  [a]
  (if (failed? a)
    a
    (let [segs (mapv segment (:segments a))]
      {:py/kind :Module
       :py/segments segs
       :py/lines (:lines a)
       :decls (filterv #(= :decl (:py/segment %)) segs)})))

(defn extent
  "An `extent` answer in hive-shape's spelling.

   `:start-line` and `:end-line`, because that is what the extent law reads.
   The tier's own `:py/col` rides along for the edit path, which is the one
   caller that needs it."
  [a]
  (if (failed? a)
    a
    {:start-line (:start-line a)
     :end-line (:end-line a)
     :py/col (or (:col a) 0)
     :py/kind (kw (:kind a))
     :py/name (:name a)}))

(defn index-answer
  "An `index` answer as hive-shape's IndexAnswer.

   Every enumerated value is keywordised here: `:language` and every edge's
   `:rel`, which IndexRelation spells as an `:enum` of keywords."
  [a]
  (if (failed? a)
    a
    (-> a
        (dissoc :ok)
        (assoc :language (kw (:language a)))
        (update :edges (fn [es] (mapv #(update % :rel kw) (or es []))))
        (update :nodes #(vec (or % [])))
        (update :packages #(vec (or % [])))
        (update :errors #(vec (or % []))))))

(defn refs-answer
  "A `refs` answer as hive-shape's RefsAnswer. `:kind` is `:def` or `:use`,
   an enum of keywords on this side and a string on the wire."
  [a]
  (if (failed? a)
    a
    (-> a
        (dissoc :ok)
        (update :sites (fn [ss] (mapv #(update % :kind kw) (or ss []))))
        (update :errors #(vec (or % []))))))

(defn check-answer
  "A `check` answer as hive-shape's CheckAnswer.

   `:runs` is kept even when empty is impossible: a passing check that names
   no run has gated nothing, and the law says so."
  [a]
  (if (failed? a)
    a
    {:ok (boolean (:ok a))
     :runs (mapv #(select-keys % [:gate :ok :output]) (or (:runs a) []))}))

(m/=> failed? [:=> [:cat :any] :boolean])
(m/=> declaration [:=> [:cat :map] :map])
(m/=> gap [:=> [:cat :map] :map])
(m/=> segment [:=> [:cat :map] :map])
(m/=> module [:=> [:cat :map] :map])
(m/=> extent [:=> [:cat :map] :map])
(m/=> index-answer [:=> [:cat :map] :map])
(m/=> refs-answer [:=> [:cat :map] :map])
(m/=> check-answer [:=> [:cat :map] :map])
