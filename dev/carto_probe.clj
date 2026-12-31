;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns carto-probe
  "Does hive-carto actually gain a Python write path when this tier mounts?

   A DEV probe, not a test: it needs hive-carto on the classpath, and this
   library must never depend on hive-carto (the dependency runs the other
   way). Run it with an -Sdeps override naming hive-carto's local root.

   What it answers is the one claim that cannot be checked from inside this
   repo: that carto's tier chain, which asks hive-shape's registry FIRST,
   picks this descriptor up and drives every verb through it without a single
   edit to hive-carto."
  (:require [hive-carto.cartography.lang.ports :as ports]
            [hive-carto.cartography.lang.tier :as tier]
            [hive-shape.lang.registry :as tiers]
            [hive-shape-python.descriptor :as d]))

(def sample
  (str "import os\n"
       "\n"
       "\n"
       "class Store:\n"
       "    @property\n"
       "    def name(self) -> str:\n"
       "        return self._name\n"
       "\n"
       "\n"
       "def top(a):\n"
       "    return a\n"))

(defn run
  []
  (println "=== BEFORE the tier is registered ===")
  (println "  carto sees a foreign tier for x.py:" (tier/foreign? "/tmp/x.py"))

  (tiers/register! d/descriptor)
  (println "=== AFTER (tiers/register! descriptor) ===")

  (let [t (tier/tier-for-path "/tmp/x.py")]
    (println "  tier resolved:      " (some? t))
    (println "  language:           " (ports/language t))
    (println "  claims .py:         " (ports/claims-extension? t "py"))
    (println "  claims .pyi:        " (ports/claims-extension? t "pyi"))
    (println "  a .clj is UNTOUCHED:" (tier/foreign? "/tmp/x.clj"))
    (println "  all-tiers:          " (mapv ports/language (tier/all-tiers)))

    (println)
    (println "=== carto drives every verb through the tier ===")
    (let [e (ports/declaration-extent t sample 5 {})]
      (println "  extent of the decorated property:" (select-keys e [:start-line :end-line])))

    (let [r (ports/edit-declaration t :replace sample 6
                                    "def name(self) -> str:\n    return self._label" {})]
      (println "  replace ->" (pr-str (:ok r)))
      (println "  re-indented into the class body:"
               (boolean (re-find #"(?m)^    def name" (:source r))))
      (println "  verify:" (pr-str (ports/verify-source t (:source r)))))

    (let [r (ports/edit-declaration t :insert-after sample 10
                                    "def bottom(b):\n    return b" {})]
      (println "  insert-after ->" (pr-str (:ok r))))

    (let [r (ports/edit-declaration t :delete sample 10 nil {})]
      (println "  delete ->" (pr-str (:ok r))))

    (let [p (ports/parse-source t sample)]
      (println "  parse -> decls:" (count (:decls p))
               "form-data?" (ports/form-data? t (first (:decls p)))))

    (let [n (first (:decls (ports/parse-source t sample)))]
      (println "  render-node round-trips:"
               (= (:py/src n) (ports/render-node t n))))

    (println "  edit-imports {}:"
             (= sample (:ok (ports/edit-imports t sample {}))))

    (let [a (ports/index-module t "test/resources/golden" {})]
      (println "  index -> nodes:" (count (:nodes a)) "edges:" (count (:edges a))))

    (let [a (ports/refs-of t "test/resources/golden" "shapely.store/open_store" {})]
      (println "  refs -> sites:" (count (:sites a))))

    (let [a (ports/pattern-of t "_F(_X)" {})]
      (println "  pattern -> holes:" (:holes a) "role:" (:role a)))))

(run)
