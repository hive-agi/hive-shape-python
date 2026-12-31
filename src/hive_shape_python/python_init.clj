;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.python-init
  "The `hive.shape.python` IAddon: the Python tier, plugged into hive-shape.

   An ADAPTER, and nothing else. `initialize!` puts this library's descriptor
   into hive-shape's language-tier registry and `shutdown!` takes it back out;
   a consumer then reaches Python through hive-shape, never by naming this
   library. hive-carto asks that registry FIRST, so mounting this addon is the
   whole of what makes carto able to read and edit Python.

   Depends on `hive.shape`, declared in the manifest, because the registry it
   writes to is that addon's extension point.

   The constructor is discovered from META-INF/hive-addons/hive-shape-python.edn.
   Thread-safe, idempotent. Registers nothing at load."
  (:require [hive-addon.protocol :as proto]
            [hive-shape.lang.registry :as tiers]
            [hive-shape.lang.toolchain :as tc]
            [hive-shape-python.bridge :as bridge]
            [hive-shape-python.descriptor :as d]
            [malli.core :as m]
            [hive-shape-python.bridge.subprocess :as sub]))

(def ^:private language
  "The key this tier registers under. The descriptor's own, never a second
   spelling of it."
  (:language d/descriptor))

(defn- ours?
  "True when the registry currently holds THIS library's tier for :python."
  []
  (= d/descriptor (tiers/tier language)))

(defn- register-deriver!
  "Teach hive-shape's toolchain where to look for a CPython.

   Registered at INITIALIZE, not at load: a deriver is a global registration,
   and a library that mutates a shared registry merely by being required is
   one a consumer cannot require without side effects."
  []
  (tc/register-deriver!
   :python
   (fn []
     (tc/first-executable
      ["/usr/bin/python3" "/usr/local/bin/python3"
       (str (System/getProperty "user.home") "/anaconda3/bin/python3")
       "python3" "python"]))))

(defn- make-addon
  "Create the Python-tier IAddon around constructor-time config."
  [_constructor-config]
  (let [state (atom {:initialized? false})]
    (reify
      proto/IAddon

      (addon-id [_] "hive.shape.python")

      (addon-type [_] :native)

      (capabilities [_] #{:shape/lang-tier :health-reporting})

      (initialize! [_ _config]
        (if (:initialized? @state)
          {:success? true :already-initialized? true}
          (try
            (register-deriver!)
            (tiers/register! d/descriptor)
            (reset! state {:initialized? true})
            {:success? true
             :errors []
             :metadata {:language language
                        :file-extensions (:extensions d/descriptor)
                        :entry-points (count (d/entry-symbols d/descriptor))
                        ;; Reported, never gated on. A tier states a
                        ;; capability; whether THIS machine can exercise it
                        ;; today is a health question, not a mount failure.
                        :interpreter-reachable? (bridge/available?)}}
            (catch clojure.lang.ExceptionInfo e
              {:success? false
               :errors [(str "hive-shape-python could not register the Python tier: "
                             (ex-message e))]
               :metadata (ex-data e)}))))

      (shutdown! [_]
        ;; Retract only what this addon put there. A tier registered by
        ;; somebody else, with :replace?, is not ours to remove.
        (when (and (:initialized? @state) (ours?))
          (tiers/unregister! language))
        (reset! state {:initialized? false})
        nil)

      (tools [_] [])

      (excluded-tools [_] #{})

      (schema-extensions [_] {})

      (health [_]
        (cond
          (not (:initialized? @state))
          {:status :down :details {:reason "not initialized"}}

          (not (ours?))
          {:status :degraded
           :details {:reason "another tier holds this language" :language language}}

          (not (bridge/available?))
          {:status :degraded
           :details {:reason "no CPython interpreter is reachable"
                     :language language
                     :python (:binary (hive-shape-python.bridge.subprocess/python))}}

          :else
          {:status :ok :details {:language language}}))

      (hooks [_] {}))))

(defn addon-ctor
  "Pure manifest constructor: config -> IAddon. The hive-addon mounter or host
   owns registration and lifecycle; hive-shape-python never self-registers."
  [config]
  (make-addon config))

(m/=> ours? [:=> [:cat] :boolean])
(m/=> addon-ctor [:=> [:cat [:maybe :map]]
                  [:fn {:error/message "an IAddon"} proto/addon?]])
