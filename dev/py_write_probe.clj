(ns py-write-probe
  "Does carto's general write verb actually write PYTHON now?

   `dev/carto_probe.clj` proves carto DRIVES the tier: extent, replace,
   insert, delete, parse, render all reach hive-shape-python through carto's
   ports. This probe asks the other question, the one that was answered `no`
   until hive-shape's edit path consulted the tier registry: can the verb that
   writes arbitrary text into a file write into a `.py` file at all?

   Run it with hive-shape and hive-carto as local roots, so the answer is
   about the working tree and not about what is published."
  (:require [clojure.java.io :as io]
            [hive-shape.fs.ops :as ops]
            [hive-shape.lang.registry :as registry]
            [hive-shape-python.descriptor :as d]))

(def sample
  (str "\"\"\"A module carto is about to edit.\"\"\"\n"
       "\n"
       "\n"
       "def greet(name: str) -> str:\n"
       "    return \"hello \" + name\n"))

(defn- temp-py []
  (let [f (java.io.File/createTempFile "py-write-probe-" ".py")]
    (.deleteOnExit f)
    (spit f sample)
    (.getAbsolutePath f)))

(defn- splice! [file range new-text]
  (ops/transactional-write!
   [{:op :raw-splice :file file :line-range range :new-text new-text}]))

;; line 5 is `    return "hello " + name`; `hello ` sits at cols 13..19
(def hello-range {:start {:line 5 :col 13} :end {:line 5 :col 19}})

(defn- judged-by
  "Which tier judged the candidate.

   A transaction HOISTS the failing op's fields to the top on refusal and
   leaves them under :results on success, so a probe that reads one path
   reports `nil` for half the outcomes it is measuring."
  [tx]
  (or (get-in tx [:diagnostic :lang/language])
      (get-in tx [:results 0 :diagnostic :lang/language])))

(defn run []
  (println "=== BEFORE the Python tier is registered ===")
  (registry/unregister! :python)
  (let [f (temp-py)
        r (splice! f hello-range "HOWDY ")]
    (println "  claims .py:      " (some? (registry/tier-for-path f)))
    (println "  splice refused:  " (= :post-splice-invalid (:reason r)))
    (println "  judged by:       " (pr-str (judged-by r)) "(nil = the Clojure reader)")
    (println "  file unchanged:  " (= sample (slurp f))))

  (println "\n=== AFTER (registry/register! descriptor) ===")
  (registry/register! d/descriptor {:replace? true})
  (let [f (temp-py)
        r (splice! f hello-range "HOWDY ")]
    (println "  claims .py:      " (some? (registry/tier-for-path f)))
    (println "  splice ok:       " (nil? (:error r)))
    (println "  judged by:       " (pr-str (judged-by r)))
    (println "  round-trips:     "
             (= (str "\"\"\"A module carto is about to edit.\"\"\"\n"
                     "\n"
                     "\n"
                     "def greet(name: str) -> str:\n"
                     "    return \"HOWDY \" + name\n")
                (slurp f))))

  (println "\n=== and the tier still REFUSES broken Python ===")
  (let [f (temp-py)
        before (slurp f)
        ;; drop the opening quote: valid text, invalid Python
        r (splice! f {:start {:line 5 :col 12} :end {:line 5 :col 13}} "")]
    (println "  splice refused:  " (= :post-splice-invalid (:reason r)))
    (println "  judged by:       " (pr-str (judged-by r)))
    (println "  tier's reason:   " (pr-str (get-in r [:diagnostic :lang/reason])))
    (println "  rolled back:     " (= before (slurp f)))))

(run)
