;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.edit-test
  "The Python-specific hazards, each pinned by the case that would break it.

   The TCK exercises the edit entries against ONE top-level declaration. Every
   test here is a case the TCK's fixture cannot reach and that a tier for a
   whitespace-insensitive language would never have to handle."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [hive-shape-python.calc.lines :as lines]
            [hive-shape-python.edit :as edit]
            [hive-shape-python.parse :as parse]
            [hive-shape-python.render :as render]))

(def nested
  "A class with a decorated property and a second method, so an edit has to
   land at column 4 rather than column 0."
  (str "import os\n"
       "\n"
       "\n"
       "class Store:\n"
       "    @property\n"
       "    def name(self) -> str:\n"
       "        return self._name\n"
       "\n"
       "    def save(self, x):\n"
       "        return os.path.join(x)\n"
       "\n"
       "\n"
       "def top(a):\n"
       "    return a\n"))

(deftest an-extent-covers-the-decorators
  ;; A replace that left `@property` behind would attach it to whatever
  ;; followed, which is a syntax error the tier would have produced itself.
  (let [e (edit/decl-extent nested 5)]
    (is (= 5 (:start-line e)) "the extent starts at the decorator, not at `def`")
    (is (= 7 (:end-line e)))
    (is (= 4 (:py/col e)))
    (is (= "name" (:py/name e))))
  (testing "addressing the `def` line finds the same declaration"
    (is (= 5 (:start-line (edit/decl-extent nested 6))))))

(deftest a-nested-replacement-is-re-indented
  ;; The whole reason this tier cannot splice like the Go and Zig ones do.
  (let [out (edit/replace-decl nested 9 "def save(self, x):\n    return os.path.abspath(x)")]
    (is (:ok out))
    (is (str/includes? (:source out) "    def save(self, x):"))
    (is (str/includes? (:source out) "        return os.path.abspath(x)"))
    (is (some? (:ok (edit/verify (:source out))))
        "a verbatim splice here is an IndentationError")))

(deftest replacing-a-declaration-with-its-own-text-is-identity
  (doseq [line [5 9 13]]
    (let [e (edit/decl-extent nested line)
          own (lines/slice nested (:start-line e) (:end-line e))]
      (is (= nested (:source (edit/replace-decl nested line own)))
          (str "line " line " was not a no-op")))))

(deftest an-edit-refuses-to-move-a-multiline-string
  ;; A literal spanning lines carries its leading whitespace as CONTENT, so a
  ;; shift edits the string rather than the layout. The tier says which case
  ;; this is instead of silently changing what the program means.
  (let [out (edit/replace-decl nested 9
                               (str "def save(self, x):\n"
                                    "    return \"\"\"\n"
                                    "not indented\n"
                                    "\"\"\"\n"))]
    (is (:error out))
    (is (= :indent-would-change-a-literal (:reason out))))

  (testing "but a shift of zero is always allowed"
    (let [src "def f():\n    return \"\"\"\nraw\n\"\"\"\n"
          e (edit/decl-extent src 1)
          own (lines/slice src (:start-line e) (:end-line e))]
      (is (= src (:source (edit/replace-decl src 1 own)))))))

(deftest deleting-the-only-member-of-a-suite-is-refused
  ;; `class C:` with its only method removed is an IndentationError. Answering
  ;; {:ok true} with source the tier's own verify rejects is worse than saying
  ;; which case this is.
  (let [only "class C:\n    def m(self):\n        return 1\n"
        out (edit/delete-decl only 2)]
    (is (:error out))
    (is (= :delete-empties-a-suite (:reason out))))

  (testing "deleting one of two members is fine"
    (let [out (edit/delete-decl nested 9)]
      (is (:ok out))
      (is (not (str/includes? (:source out) "def save")))
      (is (some? (:ok (edit/verify (:source out))))))))

(deftest insert-uses-pep8-blank-lines
  (testing "two at the margin"
    (let [out (edit/insert-decl-after nested 13 "def bottom(b):\n    return b")]
      (is (:ok out))
      (is (str/includes? (:source out) "    return a\n\n\ndef bottom(b):"))))
  (testing "one inside a suite, and indented to the suite"
    (let [out (edit/insert-decl-after nested 9 "def extra(self):\n    return 1")]
      (is (:ok out))
      (is (str/includes? (:source out) "\n    def extra(self):"))
      (is (some? (:ok (edit/verify (:source out))))))))

(deftest a-structural-edit-renders-through-cpython
  ;; The capability the Zig tier measures at 0%: change one field of a parsed
  ;; declaration and render it back.
  (let [m (parse/parse "def f(x):\n    return x + 1\n")
        decl (first (:decls m))
        renamed (-> decl
                    (assoc-in [:py/node :name] "renamed")
                    (render/touch))
        out (render/render renamed)]
    (is (string? out) (pr-str out))
    (is (str/includes? out "def renamed(x):"))
    (is (str/includes? out "return x + 1")))

  (testing "a node parsed under a depth budget refuses rather than lying"
    ;; A Return whose value was cut unparses to a bare `return`, which is a
    ;; different program.
    (let [m (parse/parse "def f(x):\n    return x + 1\n" {:depth 2})
          decl (render/touch (first (:decls m)))
          out (render/render decl)]
      (is (map? out))
      (is (= :truncated (:reason out))))))

(deftest replace-decl-with-takes-form-data
  (let [m (parse/parse "def f(x):\n    return x + 1\n")
        decl (render/touch (assoc-in (first (:decls m)) [:py/node :name] "g"))
        out (edit/replace-decl-with "def f(x):\n    return x + 1\n" 1 decl)]
    (is (:ok out))
    (is (str/includes? (:source out) "def g(x):"))))
