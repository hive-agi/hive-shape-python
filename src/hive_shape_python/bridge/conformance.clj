;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.bridge.conformance
  "What an `IAstHost` must DO, executed.

   `IAstHost` says what a host IS. That is a claim about shape only: a host
   answering `{:error \"no\"}` to everything satisfies the protocol and is
   useless. This namespace discharges the other half.

   ## Why this exists at all

   The tier ships two hosts, a subprocess one and an optional in-process one
   over libpython-clj, and a test may substitute a third. Liskov is the whole
   point of the port: whichever is installed, everything above must behave the
   same. A protocol plus a docstring asserting fidelity is not evidence; if
   nothing fails when a host drifts, a host will drift.

   So the laws live HERE, in the artifact, and run against every host on the
   classpath rather than against whichever one the test tree happened to
   build. That is the conformance half of the house rule about test doubles:
   express the contract once, where every implementation can be checked
   against it.

   Plain functions over plain data: `conform` answers a report and asserts
   nothing, so it runs from clojure.test, a REPL, or a CI script."
  (:require [clojure.string :as str]
            [hive-shape-python.bridge.port :as port]
            [malli.core :as m]))

(def sample
  "The one source string every law is stated over."
  "import os\n\n\ndef greet(name):\n    return \"hi \" + name\n")

(defn- failed?
  [a]
  (boolean (and (map? a) (:error a))))

(def laws
  "Every law an IAstHost must satisfy, weakest first.

   `:check` is `(fn [host] -> true | {:detail string})`. Throwing is a
   failure whose detail is the message: a law must never take the run down
   with it."
  [{:law/id :host/verify-accepts-valid-source
    :law/summary "A host's verify accepts source CPython accepts."
    :law/check (fn [h]
                 (let [a (port/ask h :verify {:source sample})]
                   (or (not (failed? a))
                       {:detail (str "refused valid source: " (pr-str a))})))}

   {:law/id :host/verify-refuses-broken-source
    :law/summary "A host's verify refuses source CPython rejects, as DATA."
    :law/check (fn [h]
                 (let [a (port/ask h :verify {:source "def f(:\n"})]
                   (or (failed? a)
                       {:detail (str "accepted a syntax error: " (pr-str a))})))}

   {:law/id :host/a-refusal-is-a-value
    :law/summary "An unknown op is refused as a value rather than thrown."
    :law/check (fn [h]
                 (let [a (try (port/ask h :no-such-op {})
                              (catch Throwable t {::threw (ex-message t)}))]
                   (cond
                     (::threw a) {:detail (str "threw instead of refusing: " (::threw a))}
                     (failed? a) true
                     :else {:detail (str "answered an unknown op: " (pr-str a))})))}

   {:law/id :host/parse-accounts-for-every-byte
    :law/summary "Concatenating a parse's segments reproduces the input exactly."
    :law/check (fn [h]
                 (let [a (port/ask h :parse {:source sample})]
                   (if (failed? a)
                     {:detail (pr-str a)}
                     (let [back (str/join "" (map :src (:segments a)))]
                       (or (= sample back)
                           {:detail (str "round trip lost bytes: " (pr-str back))})))))}

   {:law/id :host/render-inverts-parse-for-one-declaration
    :law/summary "A parsed declaration's structure renders back to its own source."
    :law/check (fn [h]
                 (let [a (port/ask h :parse {:source sample})
                       decl (first (filter #(= "decl" (:segment %)) (:segments a)))
                       r (port/ask h :render {:node (:node decl)})]
                   (cond
                     (failed? r) {:detail (pr-str r)}
                     (not= (str/trimr (:src decl)) (str/trimr (:source r)))
                     {:detail (str "structure rendered differently: "
                                   (pr-str (:source r)))}
                     :else true)))}

   {:law/id :host/extent-refuses-a-line-outside-the-source
    :law/summary "An out-of-range address is refused, not clamped."
    :law/check (fn [h]
                 (let [bad (remove #(failed? (port/ask h :extent {:source sample :line %}))
                                   [0 999])]
                   (or (empty? bad)
                       {:detail (str "accepted out-of-range lines " (pr-str (vec bad)))})))}

   {:law/id :host/fixpoint-is-layout-blind
    :law/summary "Two spellings of one program have the same AST dump."
    :law/check (fn [h]
                 (let [a (:dump (port/ask h :fixpoint {:source "x = [1,   2]\n"}))
                       b (:dump (port/ask h :fixpoint {:source "x = [1, 2]\n"}))]
                   (or (and a (= a b))
                       {:detail "the oracle distinguishes two spellings of one program"})))}])

(defn conform
  "Run every law against `host` and answer a report.

   Asserts nothing. `:ok` is computed FROM the runs, and an unavailable host
   runs nothing and is not ok: a host that could not answer has not passed,
   and an empty run set that reports success is the vacuous gate this kit
   exists to prevent."
  [host]
  (if-not (port/available? host)
    {:ok false
     :available? false
     :runs []
     :reason "the host is not available, so no law ran"}
    (let [runs (mapv (fn [{:keys [law/id law/summary law/check]}]
                       (let [outcome (try
                                       (let [v (check host)]
                                         (if (true? v)
                                           {:ok true}
                                           {:ok false :detail (:detail v)}))
                                       (catch Throwable t
                                         {:ok false
                                          :detail (str (.getSimpleName (class t)) ": "
                                                       (ex-message t))}))]
                         (merge {:law id :summary summary} outcome)))
                     laws)]
      {:ok (and (seq runs) (every? :ok runs))
       :available? true
       :ran (count runs)
       :passed (count (filter :ok runs))
       :runs runs})))

(m/=> conform [:=> [:cat :any] :map])
