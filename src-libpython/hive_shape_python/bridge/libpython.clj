;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.bridge.libpython
  "The optional `IAstHost`: CPython IN THIS PROCESS, over libpython-clj.

   Same helper, same ops, same answers as the subprocess host. The difference
   is a process boundary: a whole-module index pays one interpreter startup
   here and one PER CALL there.

   ## Why it is optional, and lives on its own source root

   libpython-clj binds a native CPython through JNA. That is a real
   dependency with a real failure mode (an interpreter ABI the JVM cannot
   load), and this tier must work on a cold clone without it. So the adapter
   sits under `src-libpython`, reachable only through the `:libpython` alias,
   and nothing in `src` names it. `hive-shape-python.bridge/set-host!` is how
   it is installed.

   Substitutability is MEASURED, not asserted: `bridge_test` runs
   `hive-shape-python.bridge.conformance` against every host it can build, so
   this one is held to exactly the laws the subprocess one is.

   ## Strings in, strings out

   The bridge crosses in base64-encoded JSON and comes back as a JSON string.
   Base64 because a request has to be embedded in a Python statement and JSON
   string escaping is not Python string escaping; ASCII removes the question.
   Only `str` ever crosses the boundary, so no libpython-clj value semantics,
   reference counting or GC interaction reaches this library's data."
  (:require [clojure.data.json :as json]
            [clojure.string :as str]
            [hive-shape-python.bridge.port :as port]
            [hive-shape-python.bridge.subprocess :as sub]
            [libpython-clj2.python :as py]
            [malli.core :as m])
  (:import (java.util Base64)))

(defonce ^:private booted
  (atom nil))

(def ^:private loader
  "Load the helper as a module and keep it in `__main__`.

   `importlib.util` rather than an import, because the helper is a resource
   this library extracts to a path of its choosing and is not on Python's
   module search path."
  "import base64, json, importlib.util, sys
def _hive_shape_python_load(path):
    spec = importlib.util.spec_from_file_location('hive_shape_python_pyast', path)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod
")

(defn- b64
  [^String s]
  (.encodeToString (Base64/getEncoder) (.getBytes s "UTF-8")))

(defn- boot!
  "Initialise the interpreter and load the helper. Idempotent.

   Answers the helper path on success, or a refusal. Never throws: an
   interpreter this JVM cannot load is a configuration, not a crash."
  [script]
  (or @booted
      (reset! booted
              (try
                (py/initialize!)
                (py/run-simple-string loader)
                (py/run-simple-string
                 (str "_HIVE_HELPER = _hive_shape_python_load("
                      (pr-str script) ")"))
                {:ok true :script script}
                (catch Throwable t
                  {:error (str "libpython-clj could not start CPython: "
                               (ex-message t))
                   :reason :interpreter-unavailable})))))

(defn- call
  "Run one op in-process and answer its JSON text."
  [op req]
  (let [code (str "_HIVE_OUT = json.dumps(_HIVE_HELPER.OPS[" (pr-str (name op))
                  "](json.loads(base64.b64decode(" (pr-str (b64 (json/write-str req)))
                  ").decode('utf-8'))))")
        {:keys [globals]} (py/run-simple-string code)]
    (py/->jvm (py/get-item globals "_HIVE_OUT"))))

(defn- kebab
  [k]
  (keyword (str/replace k "_" "-")))

(defrecord LibPythonHost [script]
  port/IAstHost
  (available? [_]
    (boolean (and script (:ok (boot! script)))))

  (ask [this op req]
    (let [b (boot! script)]
      (cond
        (:error b) b

        (not (port/available? this))
        {:error "libpython-clj is present but no interpreter started"
         :reason :interpreter-unavailable}

        :else
        (try
          (json/read-str (call op req) :key-fn kebab)
          (catch Throwable t
            {:error (str "the in-process helper failed: " (ex-message t))
             :reason :helper-failed}))))))

(defn host
  "An in-process host over the packaged helper.

   Same shape as `hive-shape-python.bridge.subprocess/host`, so a caller
   swapping one for the other changes one symbol."
  ([] (host {}))
  ([{:keys [script]}]
   (->LibPythonHost (or script (sub/helper-path)))))

(m/=> host [:function
            [:=> [:cat] [:fn #(satisfies? port/IAstHost %)]]
            [:=> [:cat [:maybe :map]] [:fn #(satisfies? port/IAstHost %)]]])
