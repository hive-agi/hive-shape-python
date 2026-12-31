;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.bridge-test
  "Every host on the classpath against the port's conformance kit.

   The universe is every host this build can construct, not the one host the
   test happened to build. A second adapter added later is checked by this
   suite without editing it, which is the only way Liskov is ever actually
   measured."
  (:require [clojure.test :refer [deftest is testing]]
            [hive-shape-python.bridge :as bridge]
            [hive-shape-python.bridge.conformance :as conf]
            [hive-shape-python.bridge.port :as port]
            [hive-shape-python.bridge.subprocess :as sub]))

(defn hosts
  "Every IAstHost this build can construct.

   The libpython-clj adapter lives on the `:libpython` source root and is
   resolved DYNAMICALLY. Its absence from the committed deps.edn is a genuine
   classpath fact, and a suite that refused to run without it would gate on a
   dependency the cold clone must not need. `requiring-resolve` THROWS on a
   namespace that is not there rather than answering nil, so the absence is
   caught rather than tested for."
  []
  (cond-> {:subprocess (sub/host)}
    :always
    (merge (try
             (when-let [f (requiring-resolve 'hive-shape-python.bridge.libpython/host)]
               {:libpython (f)})
             (catch Throwable _ nil)))))

(deftest every-host-satisfies-the-port
  (doseq [[label host] (hosts)]
    (testing (str "host " label)
      (is (satisfies? port/IAstHost host)))))

(deftest every-available-host-obeys-every-law
  (doseq [[label host] (hosts)]
    (testing (str "host " label)
      (if-not (port/available? host)
        (println "SKIP:" label "is not available on this machine")
        (let [r (conf/conform host)]
          (doseq [{:keys [law ok detail summary]} (:runs r)]
            (is ok (str law " — " summary " — " detail)))
          (is (:ok r))
          (is (= (count conf/laws) (:ran r))
              "a law that did not run has not passed"))))))

(deftest a-refusal-is-never-a-throw
  (testing "the facade turns a broken host into a value"
    (let [broken (reify port/IAstHost
                   (available? [_] true)
                   (ask [_ _ _] (throw (ex-info "the host exploded" {}))))]
      (let [a (bridge/ask broken :verify {:source "x = 1\n"})]
        (is (bridge/failed? a))
        (is (= :bridge-threw (:reason a))))))

  (testing "an unavailable host refuses rather than pretending"
    (let [absent (sub/->SubprocessHost "/definitely/not/a/python" nil 1000)]
      (is (false? (port/available? absent)))
      (let [a (bridge/ask absent :verify {:source "x = 1\n"})]
        (is (bridge/failed? a))
        (is (= :python-absent (:reason a)))))))

(deftest a-reason-is-always-a-keyword
  ;; JSON has no keywords, so the helper spells :reason as a string. Every
  ;; other refusal in hive-shape spells it as a keyword, and a caller should
  ;; not have to match on both.
  (let [a (bridge/ask :verify {:source "def f(:\n"})]
    (is (bridge/failed? a))
    (is (keyword? (:reason a)))
    (is (= :syntax-error (:reason a)))))
