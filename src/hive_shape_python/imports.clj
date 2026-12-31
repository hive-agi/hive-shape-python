;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.imports
  "A file's dependency header, edited as a whole.

   Separate from `:edit` because an import is not addressable by a
   declaration's qn, and a tier entry rather than a caller's string surgery
   because what the header looks like is the language's business.

   ## What a path IS here

   The DOTTED MODULE, spelled as Python spells it: `os`, `os.path`,
   `basilisp.lang.runtime`. Both statement forms name one:

       import os.path              -> os.path
       from basilisp.lang import x -> basilisp.lang

   A RELATIVE import (`from . import x`) names no absolute module and is
   therefore not addressable by a path. It is left alone by every operation
   rather than matched by a guess, and it is never removed by accident.

   Removing a path drops the WHOLE statement naming it, so removing
   `basilisp.lang` from `from basilisp.lang import x, y` takes both names with
   it. That is stated because the alternative, rewriting the name list, is a
   different edit than the one the caller asked for.

   ## Both directions are total

   `{}` is the identity. Removing a path the file never declared succeeds and
   changes nothing, because a caller asking for an absent import to be gone
   already has what it wants. Adding one that is present is likewise a no-op.
   Remove is applied before add, so naming a path in both is a re-spelling
   rather than a race."
  (:require [clojure.string :as str]
            [hive-shape-python.parse :as parse]
            [hive-shape-python.render :as render]
            [hive-shape.lang.schema :as ls]
            [malli.core :as m]))

(def ^:private import-kinds
  "The two statement kinds that declare a dependency."
  #{:Import :ImportFrom})

(defn- paths-of
  "Every module path the segment `seg` declares, or nil when it declares none.

   A relative import answers nil: `:module` is absent and `:level` is
   positive, so there is no absolute path to match it by."
  [seg]
  (when (import-kinds (:py/kind seg))
    (let [n (:py/node seg)]
      (case (:py/kind seg)
        :Import (into [] (keep :name) (:names n))
        :ImportFrom (when-let [m (:module n)] [m])
        nil))))

(defn- declares?
  "True when `seg` declares any of `paths`."
  [paths seg]
  (boolean (some (set paths) (paths-of seg))))

(defn- last-import-index
  "The index of the last segment declaring a dependency, or nil."
  [segs]
  (some->> (keep-indexed (fn [i s] (when (seq (paths-of s)) i)) segs)
           seq
           last))

(defn- already
  "Every path the module already declares."
  [segs]
  (into #{} (mapcat paths-of) segs))

(defn edit-imports
  "Apply `ops` to `source`'s dependency header.

   -> {:ok source} | {:error ... :reason ...}. `ops` is hive-shape's
   ImportOps: `{:remove [path] :add [path]}`, both optional.

   The answer is spelled `{:ok source}` rather than `{:source source}`,
   because that is what hive-shape's import laws read. The three entry
   families each spell their success differently and a tier does not get to
   harmonise them."
  [source ops]
  (cond
    (not (string? source))
    {:error "edit-imports wants source text" :reason :not-source}

    (not (ls/valid-import-ops? ops))
    {:error (str "not ImportOps: " (pr-str ops))
     :reason :invalid-ops}

    :else
    (let [module (parse/parse source)]
      (if (:error module)
        module
        (let [segs (vec (:py/segments module))
              remove-set (set (:remove ops))
              kept (if (empty? remove-set)
                     segs
                     (vec (remove #(declares? remove-set %) segs)))
              have (already kept)
              adds (vec (remove have (:add ops)))
              at (last-import-index kept)
              text (str/join "" (map #(str "import " % "\n") adds))
              segs' (cond
                      (empty? adds) kept
                      (some? at) (vec (concat (subvec kept 0 (inc at))
                                              [{:py/kind :Gap :py/segment :gap :py/src text}]
                                              (subvec kept (inc at))))
                      :else (vec (cons {:py/kind :Gap :py/segment :gap :py/src text} kept)))
              out (render/render-file (assoc module :py/segments segs'))]
          (if (string? out)
            {:ok out}
            out))))))

(m/=> edit-imports [:=> [:cat :any :any] :map])
