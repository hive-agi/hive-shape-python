;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.bridge.subprocess
  "The default `IAstHost`: CPython in a child process.

   Available wherever a `python3` is, and it adds NO dependency: the helper is
   stdlib-only, so the tier's parser is the same one that will run the code.
   The in-process adapter over libpython-clj is optional and lives behind the
   `:libpython` alias; a cold clone never needs a native binding to use this
   tier.

   The helper is a RESOURCE, so it travels inside the jar. When it cannot be
   run from where it sits (a jar entry is not a file), it is extracted once
   per content digest into the temp directory, which makes the extraction
   idempotent across processes and correct across upgrades: a changed helper
   is a different digest and therefore a different file."
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [hive-shape.lang.toolchain :as tc]
            [hive-shape-python.bridge.port :as port]
            [malli.core :as m])
  (:import (java.security MessageDigest)
           (java.util.concurrent TimeUnit)))

(def ^:const helper-resource
  "Where the CPython helper sits on the classpath."
  "hive_shape_python/pyast.py")

(def ^:const default-timeout-ms
  "How long any one op may take.

   Generous because `:check` runs the module's own gates, which legitimately
   compile a whole tree. A hung helper is still bounded: the process is
   destroyed and the op answers a refusal, because a bridge that blocks
   forever takes its caller down with it."
  600000)

(defn- digest
  "A short hex digest of `bytes`, for naming the extracted helper."
  [^bytes bs]
  (let [md (MessageDigest/getInstance "SHA-256")]
    (->> (.digest md bs)
         (take 8)
         (map #(format "%02x" %))
         (apply str))))

(defn- extract!
  "Copy the helper out of the classpath and answer its path.

   Named by content digest, so two processes racing write the same bytes to
   the same name and an upgraded helper never reuses a stale file."
  [url]
  (let [bs (with-open [in (io/input-stream url)]
             (.readAllBytes in))
        dir (io/file (System/getProperty "java.io.tmpdir") "hive-shape-python")
        f (io/file dir (str "pyast-" (digest bs) ".py"))]
    (.mkdirs dir)
    (when-not (.isFile f)
      (let [tmp (io/file dir (str ".pyast-" (System/nanoTime) ".tmp"))]
        (io/copy bs tmp)
        (.renameTo tmp f)))
    (.getAbsolutePath f)))

(def helper-path
  "The absolute path of the helper script, or nil when it is not on the
   classpath. Memoised: the answer is a property of the classpath."
  (memoize
   (fn []
     (when-let [url (io/resource helper-resource)]
       (if (= "file" (.getProtocol url))
         (.getPath url)
         (extract! url))))))

(defn python
  "Where CPython is, by hive-shape's documented precedence.

   Resolution is the toolchain's, not this library's: config.edn, then the
   environment, then a registered deriver, then PATH. Answers the toolchain's
   map, so a caller can report WHICH rung decided rather than only that the
   interpreter is missing."
  []
  (tc/resolve-binary :python {:env "HIVE_PYTHON" :default "python3"}))

(defn- kebab
  "A JSON key as a Clojure keyword: `start_line` -> `:start-line`.

   The wire is snake_case because it is Python's; the answer is kebab-case
   because it is hive-shape's, and `:start-line` is the exact spelling the
   extent law reads."
  [k]
  (keyword (str/replace k "_" "-")))

(defn- snake
  "The inverse of `kebab`: `:start-line` -> `start_line`.

   Applied to every request key, so the two directions are symmetric. This is
   not cosmetic: a node's structural fields cross the wire in both directions,
   and CPython looks them up by the exact names in `cls._fields`. A request
   that kebabed `type_comment` on the way in and did not snake it on the way
   out would silently drop that field from every reconstructed node."
  [k]
  (str/replace (name k) "-" "_"))

(defn- run
  "Run `binary script op`, feeding `req` as JSON on stdin.

   Both streams are drained on their own threads BEFORE waiting, because a
   child that fills its stdout pipe blocks forever while its parent waits for
   it to exit, and an index of a large tree fills it easily."
  [binary script op req timeout-ms]
  (try
    (let [pb (ProcessBuilder. ^java.util.List (vec [binary script (name op)]))
          p (.start pb)
          out (future (slurp (.getInputStream p)))
          err (future (slurp (.getErrorStream p)))]
      (with-open [w (io/writer (.getOutputStream p))]
        (.write w ^String (json/write-str req :key-fn snake)))
      (if (.waitFor p timeout-ms TimeUnit/MILLISECONDS)
        {:exit (.exitValue p) :out @out :err @err}
        (do (.destroyForcibly p)
            {:exit -1 :out "" :err (str "the helper did not answer in " timeout-ms "ms")})))
    (catch Throwable t
      {:exit -1 :out "" :err (str (.getSimpleName (class t)) ": " (ex-message t))})))

(defrecord SubprocessHost [binary script timeout-ms]
  port/IAstHost
  (available? [_]
    (boolean (and binary script
                  (tc/executable? binary)
                  (.isFile (io/file ^String script)))))

  (ask [this op req]
    (if-not (port/available? this)
      {:error (str "no CPython to ask: " (pr-str binary)
                   (when-not script " and the helper is not on the classpath"))
       :reason :python-absent}
      (let [{:keys [out err]} (run binary script op req (or timeout-ms default-timeout-ms))]
        (if (str/blank? out)
          {:error (str "the CPython helper answered nothing"
                       (when-not (str/blank? err) (str ": " (str/trim err))))
           :reason :helper-failed}
          (try
            (json/read-str out :key-fn kebab)
            (catch Throwable t
              {:error (str "the helper's answer is not JSON: " (ex-message t))
               :reason :bad-answer
               :saw (subs out 0 (min 200 (count out)))})))))))

(defn host
  "A subprocess host over the resolved interpreter and the packaged helper.

   Takes no arguments in its common form because every part of it is resolved
   rather than configured; the opts arity exists for a caller pinning an
   interpreter, which is what a test that must not depend on PATH does."
  ([] (host {}))
  ([{:keys [binary script timeout-ms]}]
   (->SubprocessHost (or binary (:binary (python)))
                     (or script (helper-path))
                     (or timeout-ms default-timeout-ms))))

(m/=> helper-path [:=> [:cat] [:maybe :string]])
(m/=> python [:=> [:cat] :map])
(m/=> host [:function
            [:=> [:cat] [:fn {:error/message "an IAstHost"}
                         #(satisfies? port/IAstHost %)]]
            [:=> [:cat [:maybe :map]] [:fn #(satisfies? port/IAstHost %)]]])
