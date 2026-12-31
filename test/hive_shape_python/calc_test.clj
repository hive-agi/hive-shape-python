;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.calc-test
  "The pure bottom stratum. No Python, no I/O, no bridge.

   These run in microseconds and are where the indentation arithmetic is
   actually pinned; the TCK exercises it only through one fixture."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [clojure.test.check.clojure-test :refer [defspec]]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [hive-shape-python.calc.indent :as indent]
            [hive-shape-python.calc.lines :as lines]))

(deftest a-splice-preserves-the-file-ending
  (testing "a file that ended with a newline still does"
    (is (= "a\nX\nc\n" (lines/splice "a\nb\nc\n" 2 2 "X"))))
  (testing "and a file that did not, still does not"
    ;; A splice that normalises the ending makes an edit nobody asked for and
    ;; turns every no-op replace into a diff.
    (is (= "a\nX\nc" (lines/splice "a\nb\nc" 2 2 "X")))))

(deftest a-splice-with-from-past-to-inserts
  (is (= "a\nb\nNEW\nc\n" (lines/splice "a\nb\nc\n" 3 2 "NEW"))))

(deftest replacing-a-slice-with-itself-is-identity
  (let [src "a\nb\nc\nd\n"]
    (is (= src (lines/splice src 2 3 (lines/slice src 2 3))))))

(deftest blank-lines-do-not-drag-the-margin-to-zero
  ;; A blank line inside a declaration is not evidence that the declaration
  ;; sits at the margin.
  (is (= 4 (indent/common-indent "    def f():\n\n        return 1"))))

(deftest dedent-leaves-blank-lines-alone
  (let [out (indent/dedent "    a\n\n    b")]
    (is (= "a\n\nb" out))
    (is (not (str/includes? out "  \n")) "no trailing whitespace was invented")))

(deftest indent-to-its-own-column-is-identity
  ;; The law that makes replacing a declaration by its own text a no-op, and a
  ;; no-op replace is what says an edit can be retried.
  (doseq [text ["def f():\n    return 1"
                "    def m(self):\n        return 2"
                "        x = 1"]]
    (is (= text (indent/indent-to text (indent/common-indent text))))))

(deftest a-zero-shift-is-always-multiline-safe
  (is (true? (indent/multiline-safe? 0 [{:line 1 :end-line 3}])))
  (is (false? (indent/multiline-safe? 4 [{:line 1 :end-line 3}])))
  (is (true? (indent/multiline-safe? 4 []))))

(defspec indent-to-then-dedent-recovers-the-margin 200
  (prop/for-all [col (gen/choose 0 12)
                 body (gen/vector (gen/elements ["a = 1" "    b = 2" "return x" ""]) 1 6)]
    (let [text (str/join "\n" (cons "def f():" body))
          out (indent/indent-to text col)]
      (= col (indent/common-indent out)))))

(defspec a-slice-of-a-splice-is-what-was-spliced 200
  (prop/for-all [n (gen/choose 1 8)
                 at (gen/choose 1 8)]
    (let [src (str/join "\n" (map #(str "line" %) (range n)))
          src (str src "\n")
          at (min at n)
          out (lines/splice src at at "REPLACED")]
      (= "REPLACED" (lines/slice out at at)))))
