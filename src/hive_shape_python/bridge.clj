;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.bridge
  "The one place this library asks CPython anything.

   Every tier entry that needs a parser goes through `ask`, so there is a
   single seam to stub in a test and a single place a second adapter is
   installed. The default host is the subprocess one; `set-host!` swaps it,
   which is how the optional libpython-clj adapter is mounted and how a test
   substitutes a double without redefining a var.

   Capture-by-Var applies: the host is read from the atom AT CALL TIME, never
   closed over at load, so a swap takes effect for callers that were already
   wired."
  (:require [hive-shape-python.bridge.port :as port]
            [hive-shape-python.bridge.subprocess :as sub]
            [malli.core :as m]))

(defonce ^:private current
  (atom nil))

(defn set-host!
  "Install `h` as the host every later `ask` uses. Answers `h`.

   nil restores the default, so a test's fixture can put the world back
   without knowing what was there before."
  [h]
  (reset! current h)
  h)

(defn default-host
  "The host in force: whatever was installed, else a subprocess host.

   Built once and cached, because resolving the interpreter and extracting
   the helper are the expensive parts and neither changes inside a process."
  []
  (or @current
      (let [h (sub/host)]
        (compare-and-set! current nil h)
        @current)))

(defn available?
  "True iff CPython can be reached right now. Never throws.

   The runtime probe the descriptor deliberately does not encode: a tier
   states a capability, and whether this machine can exercise it today is a
   different question asked here."
  []
  (try (port/available? (default-host)) (catch Throwable _ false)))

(defn ask
  "Run helper op `op` with `req`, answering data.

   A refusal is a value carrying `:error`, which is the one convention every
   entry point in hive-shape shares, so a caller never has to tell a thrown
   failure from an answered one.

   `:reason` is keywordised here. JSON has no keywords, so the helper spells
   it as a string, and every other refusal in hive-shape spells it as a
   keyword; normalising once at the seam is what stops a caller from having to
   match on both."
  ([op req] (ask (default-host) op req))
  ([host op req]
   (try
     (let [a (port/ask host op req)]
       (if (and (map? a) (string? (:reason a)))
         (update a :reason keyword)
         a))
     (catch Throwable t
       {:error (str "the CPython bridge threw: " (ex-message t))
        :reason :bridge-threw}))))

(defn failed?
  "True when `answer` is a refusal rather than an answer."
  [answer]
  (boolean (and (map? answer) (:error answer))))

(m/=> set-host! [:=> [:cat :any] :any])
(m/=> available? [:=> [:cat] :boolean])
(m/=> failed? [:=> [:cat :any] :boolean])
(m/=> ask [:function
           [:=> [:cat :keyword [:maybe :map]] :any]
           [:=> [:cat :any :keyword [:maybe :map]] :any]])
