;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.fixture
  "What the conformance kit is driven with: one source string and one module
   root on disk.

   Separate from the test that runs it, because more than one test needs the
   same subject and because a fixture that drifts from the golden module on
   disk is how a module-rung law starts measuring nothing."
  (:require [clojure.java.io :as io]
            [hive-shape-python.parse :as parse]))

(def sample
  "Canonical Python for the behaviour rung.

   Two top-level declarations, one of them documented and both replaceable
   without emptying a suite, plus an import so the import laws have a header
   to leave alone. `def greet` starts at line 6.

   `add`, LAST so the line-addressed laws keep their lines, is the
   declaration the evidence laws lower: fully annotated, one arithmetic
   return. `greet` is the one they refuse: its body concatenates a string."
  (str "\"\"\"Sample module.\"\"\"\n"
       "\n"
       "import os\n"
       "\n"
       "\n"
       "def greet(name: str) -> str:\n"
       "    \"\"\"Say hello.\"\"\"\n"
       "    return \"hello \" + name\n"
       "\n"
       "\n"
       "def farewell(name: str) -> str:\n"
       "    return \"bye \" + name\n"
       "\n"
       "\n"
       "def add(a: int, b: int) -> int:\n"
       "    return a + b\n"))

(def golden-root
  "The module root the module rung walks. Absolute, so the refs law can slurp
   a site's file by joining the root to a relative path."
  (.getAbsolutePath (io/file "test/resources/golden")))

(def fixture
  "A `hive-shape.lang.tck` Fixture over `sample` and the golden module.

   `:ref-id` names `open_store`, whose name occurs exactly once as a
   definition. A name declared twice in one module (`save`, on both `Store`
   and `Cache`) is resolved LEXICALLY by this tier, so it would not be an
   honest subject for a law about telling a definition from a use.

   `:provable-decl` is `add` and `:unprovable-decl` is `greet`, both as this
   tier's own `:parse` answers them, and PRESENT only when that parse
   succeeded: an absent key skips the evidence laws, where a nil one would
   fail them for the wrong reason."
  (let [decls (:decls (parse/parse sample))
        decl  (fn [n] (first (filter #(= n (:py/name %)) decls)))]
    (merge {:source        sample
            :decl-line     6
            :new-text      "def greet(name: str) -> str:\n    return \"HELLO \" + name"
            :absent-import "nowhere.at.all"
            :root          golden-root
            :ref-id        "shapely.store/open_store"}
           (when-let [d (decl "add")] {:provable-decl d})
           (when-let [d (decl "greet")] {:unprovable-decl d}))))
