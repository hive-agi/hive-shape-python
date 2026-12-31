;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.vocab-test
  "The derived vocabulary against the interpreter it was derived from.

   The universe here is read from CPython, NOT from the resource: a check that
   drew its universe from the file it is checking would be `X subset of X`,
   true for every X including one missing every kind added since it was
   written."
  (:require [clojure.test :refer [deftest is testing]]
            [hive-shape-python.bridge :as bridge]
            [hive-shape-python.schema :as s]))

(deftest the-resource-agrees-with-the-running-interpreter
  (let [live (bridge/ask :vocab {})]
    (if (bridge/failed? live)
      (println "SKIP: no CPython reachable;" (:error live))
      (let [live-kinds (into #{} (map (comp keyword :name)) (:kinds live))
            resource-kinds (s/kinds)]
        (testing "the universe comes from the interpreter, not from the file"
          (is (pos? (count live-kinds))))
        (testing "no kind the interpreter declares is missing from the resource"
          (is (empty? (remove resource-kinds live-kinds))
              (str "regenerate dev/pyast/census.py; missing: "
                   (pr-str (vec (take 10 (remove resource-kinds live-kinds)))))))
        (testing "and none is invented"
          (is (empty? (remove live-kinds resource-kinds))))
        (testing "CPython's own spelling survives the wire"
          ;; The kinds cross the wire as VALUES precisely so a key-rewriting
          ;; JSON reader cannot turn `match_case` into a class that does not
          ;; exist.
          (is (contains? live-kinds :match_case))
          (is (contains? live-kinds :expr_context)))))))

(deftest a-sum-is-never-an-instantiable-kind
  ;; The ASDL sums (stmt, expr, operator...) are abstract. A node whose kind
  ;; is a sum could never have been produced by a parse.
  (let [sums (s/sums)]
    (is (pos? (count sums)))
    (is (contains? sums :stmt))
    (is (contains? sums :expr))))

(deftest validate-gates-something
  (testing "form data is accepted"
    (is (s/node? {:py/kind :FunctionDef}))
    (is (s/node? {:py/kind :Gap :py/segment :gap :py/src ""})))
  (testing "a value from no form vocabulary at all is refused"
    ;; The exact values hive-shape's validate law probes with. A validate that
    ;; accepts everything gates nothing.
    (is (every? false? (map s/node? [::not-a-node 42 "" nil [::nope]])))
    (is (false? (s/node? {:py/kind :NoSuchNodeKind})))))
