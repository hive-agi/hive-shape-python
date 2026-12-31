;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.tck-test
  "The tier against hive-shape's conformance kit, at all three rungs."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [hive-shape.lang.tck :as tck]
            [hive-shape-python.descriptor :as d]
            [hive-shape-python.fixture :as fx]))

(defn- report []
  (tck/conform d/descriptor fx/fixture))

(deftest the-python-tier-conforms-at-every-rung
  (let [r (report)]
    (when-not (:ok r)
      (println (str/join "\n" (tck/explain r))))
    (is (:ok r) "every law hive-shape publishes holds for the Python tier")

    (testing "a SKIP is not a pass"
      ;; The tally is asserted, not the boolean. A tier that skipped ten laws
      ;; and passed nineteen also reports :ok true, and that is how a broken
      ;; entry hides behind a green suite.
      (is (empty? (:skips r))
          (str "skipped: " (pr-str (mapv (juxt :law :reason) (:skips r))))))

    (testing "every published law actually ran"
      (is (= (count (tck/laws)) (count (:runs r)))))

    (testing "each rung is measured, and the report says which"
      (let [{:rung/keys [descriptor behaviour module]} (:rungs r)]
        (is (pos? (:ran descriptor)))
        (is (pos? (:ran behaviour)))
        (is (pos? (:ran module))
            "the module rung shells out; zero here means it never ran")
        (is (zero? (+ (:failed descriptor) (:failed behaviour) (:failed module))))))))

(deftest the-descriptor-is-a-langtier
  (testing "validated against hive-shape's schema, never a private copy"
    (is (d/valid-descriptor? d/descriptor)))
  (testing "python is not a language hive-shape implements itself"
    (is (= :python (:language d/descriptor))))
  (testing "the formatter is nil, deliberately"
    ;; Python ships no canonical formatter. Naming black or ruff here would
    ;; claim the language owns a format it does not own.
    (is (nil? (:formatter d/descriptor))))
  (testing "no block comment, because Python's tokenizer knows only #"
    (is (= {:line "#"} (:comment d/descriptor)))))
