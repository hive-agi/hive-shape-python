;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.resolve-test
  "The scope and import resolver, measured against a module built to break it.

   `test/resources/scopekit/probe/core.py` writes the name `load` eight times
   and means the module-level declaration exactly three of them. The other
   five are a parameter, two comprehension variables, a class attribute and an
   attribute on `self`. A resolver that reports eight sites at one confidence
   is not wrong about any single site -- it is wrong about the SET, which is
   what a rename consumes.

   These are laws over the two entries a consumer plans a refactor from, so
   they assert the resolved TARGET and the GRADE, never merely that an answer
   came back."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [hive-shape.lang.schema :as ls]
            [hive-shape-python.index :as index]
            [hive-shape-python.refs :as refs]
            [malli.core :as m]))

(def ^:private root
  (.getAbsolutePath (io/file "test/resources/scopekit")))

(defn- calls-from
  "Every `:calls` target `qn` reaches, as {to confidence}."
  [edges qn]
  (into {} (for [e edges :when (and (= qn (:from e)) (= :calls (:rel e)))]
             [(:to e) (:confidence e)])))

;; =============================================================================
;; Imports: a callee belongs to the module that DECLARES it
;; =============================================================================

(deftest an-imported-callee-resolves-to-its-own-module
  (let [es (:edges (index/index-module root nil))]
    (testing "a dotted module alias carries the whole path"
      ;; `import os.path as osp` then `osp.join(...)`. Before the import table
      ;; existed this read as `probe.core/join`: an edge pointing at a
      ;; declaration the module does not have, and one that would COLLIDE with
      ;; a `join` the module may legitimately gain later.
      (is (= 0.9 (get (calls-from es "probe.core/uses") "os.path/join"))))

    (testing "a plain import resolves through its head"
      (is (= 0.9 (get (calls-from es "probe.core/load") "json/loads"))))

    (testing "a from-import names the module it was taken from"
      (is (= 0.9 (get (calls-from es "probe.core/uses")
                      "collections/OrderedDict"))))

    (testing "a RELATIVE from-import is resolved against the package"
      ;; `from .other import helper`, written inside `probe.core`, reaches
      ;; `probe.other` -- not `other`, and not `probe.core.other`.
      (is (= 0.9 (get (calls-from es "probe.core/uses") "probe.other/helper"))))

    (testing "a builtin is a builtin, not a member of this module"
      (is (= 0.9 (get (calls-from es "probe.core/load") "builtins/open")))
      (is (= 0.9 (get (calls-from es "probe.core/uses") "builtins/len"))))

    (testing "a declaration this answer reported is reached at full confidence"
      (is (= 1.0 (get (calls-from es "probe.core/uses") "probe.core/load"))))))

(deftest an-unresolved-callee-is-unqualified-and-says-so
  ;; `def shadowed(load): return load()` -- the callee is the PARAMETER. The
  ;; tier cannot say what it holds, so the edge carries a bare name. Every
  ;; node id contains a `/`, so an unqualified `:to` can never JOIN onto a
  ;; node by accident; the alternative, pinning it to the current module, both
  ;; misdirects the edge and looks resolved.
  (let [es (:edges (index/index-module root nil))
        to (calls-from es "probe.core/shadowed")]
    (is (= {"load" 0.2} to))
    (is (not (str/includes? (ffirst to) "/"))
        "an unresolved target must not look like a node id")))

(deftest every-edge-target-is-either-qualified-or-low-confidence
  ;; The invariant behind both laws above, stated over the whole answer: a
  ;; target the tier could not place must never arrive dressed as one it could.
  (doseq [e (:edges (index/index-module root nil))]
    (when-not (str/includes? (:to e) "/")
      (is (<= (:confidence e) 0.3)
          (str "unqualified target at full confidence: " (pr-str e))))))

;; =============================================================================
;; Scope: which occurrences a rename may touch
;; =============================================================================

(def ^:private expected-load-sites
  "Every occurrence of `load` in probe/core.py, with what it actually means.

   Line 27 is the subtle one: a method body reaching the MODULE `load` past
   `Holder.load`, because a class scope is not in the lookup chain of a scope
   nested inside it. A resolver that walks parents naively grades it 0.1 and a
   rename then silently skips a real call site."
  {[9 5]   [:def 1.0]      ; the declaration
   [16 12] [:use 0.1]      ; shadowed by the parameter
   [20 13] [:use 0.1]      ; the comprehension's element
   [20 22] [:use 0.1]      ; the comprehension's target
   [24 5]  [:use 0.1]      ; a class attribute of the same name
   [27 16] [:use 1.0]      ; class scope skipped: this IS the module's load
   [30 21] [:use 0.1]      ; self.load reaches an instance, never a module
   [35 21] [:use 1.0]})    ; a plain call

(deftest scope-decides-which-sites-a-rename-may-touch
  (let [a     (refs/refs root "probe.core/load" nil)
        found (into {} (for [s (:sites a)]
                         [[(:line s) (:col s)] [(:kind s) (:confidence s)]]))]
    (testing "nothing lexical is dropped"
      ;; The answer stays a SUPERSET. A caller that ignores the grade behaves
      ;; exactly as the purely lexical tier did; grading adds information and
      ;; removes none, which is what keeps this change safe for consumers that
      ;; have not learned to read `:confidence` yet.
      (is (= (set (keys expected-load-sites)) (set (keys found)))))

    (testing "each occurrence is graded by what it actually binds to"
      (is (= expected-load-sites found)))

    (testing "exactly three sites are the declaration"
      (is (= #{[9 5] [27 16] [35 21]}
             (set (for [[k [_ c]] found :when (= 1.0 c)] k)))))))

(deftest the-import-statement-is-a-site
  ;; `from shapely.store import Store` NAMES the declaration. A rename that
  ;; rewrites every use and leaves the import behind produces a module that no
  ;; longer resolves -- so the binding site is a site, at full confidence.
  (let [golden (.getAbsolutePath (io/file "test/resources/golden"))
        a      (refs/refs golden "shapely.store/Store" nil)
        in     (filter #(= "shapely/shape.py" (:file %)) (:sites a))]
    (is (= 2 (count in))
        "the import line and the annotation both name Store")
    (is (some #(and (= 3 (:line %)) (= 1.0 (:confidence %))) in)
        "the `from ... import Store` line is a full-confidence site")
    (testing "the range slices exactly the identifier"
      (doseq [s in]
        (is (= 5 (- (:end-col s) (:col s))))))))

(deftest a-same-named-declaration-elsewhere-is-not-a-site
  ;; `save` is declared on BOTH Store and Cache. Each has its own id, so an
  ;; answer for one must not report the other's definition: a rename planned
  ;; from it would move a declaration the caller never named.
  (let [golden (.getAbsolutePath (io/file "test/resources/golden"))
        a      (refs/refs golden "shapely.store/Store.save" nil)
        defs   (filter #(= :def (:kind %)) (:sites a))]
    (is (= 1 (count defs)))
    (is (= 18 (:line (first defs))))))

(deftest an-annotated-receiver-is-resolved-from-the-annotation
  ;; `store.name` cannot be resolved without knowing what `store` holds -- but
  ;; when the author wrote `store: Store`, they already said. An annotation is
  ;; STATIC, so ignoring it discards resolution that is sitting in the source.
  ;;
  ;; `probe/holder.py` declares `value` on BOTH Box and Other, so the fixture
  ;; can tell the three cases apart instead of just rewarding a guess.
  (let [sites (->> (refs/refs root "probe.holder/Box.value" nil)
                   :sites
                   (filter #(= "probe/typed.py" (:file %)))
                   (into {} (map (juxt :line :confidence))))]
    (testing "annotated as the target's class: near-certain"
      (is (= 0.9 (get sites 6))))

    (testing "annotated as a DIFFERENT class: this is not that declaration"
      ;; The discriminating case. A tier that only looked for a matching
      ;; annotation, rather than reading whichever annotation is there, grades
      ;; this the same 0.5 as an unannotated receiver and learns nothing.
      (is (= 0.1 (get sites 10))))

    (testing "unannotated: still an honest guess, never promoted"
      (is (= 0.5 (get sites 14))))))

(deftest what-an-annotation-does-and-does-not-say
  (let [sites (->> (refs/refs root "probe.holder/Box.value" nil)
                   :sites
                   (filter #(= "probe/typed.py" (:file %)))
                   (into {} (map (juxt :line :confidence))))]
    (testing "a subscripted annotation is NOT unwrapped"
      ;; `items: list[Box]` does not mean `items` is a Box. Reaching into the
      ;; subscript to claim a confident receiver would be precisely the
      ;; confident-wrong answer the grading exists to prevent, so a subscript
      ;; reads as NO annotation and the site stays the honest guess.
      (is (= 0.5 (get sites 18))))

    (testing "a string forward reference IS resolved"
      ;; `b: \"Box\"` is how Python spells a type that is not defined yet. It
      ;; is an annotation the author wrote, so it is read like one.
      (is (= 0.9 (get sites 22))))))

;; =============================================================================
;; The contract still holds
;; =============================================================================

(deftest graded-answers-are-still-the-published-shape
  ;; `:confidence` is an OPTIONAL key on hive-shape's RefSite, so adding it
  ;; must not move this tier off the contract every other tier is on.
  (let [a (refs/refs root "probe.core/load" nil)]
    (is (m/validate ls/RefsAnswer a)
        (pr-str (m/explain ls/RefsAnswer a))))
  (let [a (index/index-module root nil)]
    (is (m/validate ls/IndexAnswer a)
        (pr-str (m/explain ls/IndexAnswer a)))))
