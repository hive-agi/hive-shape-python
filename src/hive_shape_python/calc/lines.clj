;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.calc.lines
  "Line arithmetic over source text.

   The bottom stratum: pure calculations, no Python, no I/O, nothing about
   Python the language. Everything here would read the same for any
   line-oriented text, which is the test that it belongs at this layer.

   Lines are addressed 1-based and INCLUSIVE at both ends, because that is how
   `ast` reports them and how hive-shape's `:extent` is spelled. Converting
   once, here, is what keeps an off-by-one from being re-derived in five
   callers."
  (:require [clojure.string :as str]
            [malli.core :as m]))

(defn line-vec
  "`source` as a vector of lines, without terminators."
  [source]
  (vec (str/split-lines source)))

(defn line-count
  "How many lines `source` has."
  [source]
  (count (line-vec source)))

(defn newline-terminated?
  "True when `source` ends with a newline.

   Carried through every splice rather than assumed. Python files end with one
   by convention, and a tier that ADDS one to a file that had none fails the
   identity law for a reason that has nothing to do with the edit."
  [source]
  (str/ends-with? source "\n"))

(defn in-range?
  "True when 1-based `line` addresses a line of `source`."
  [source line]
  (and (integer? line) (<= 1 line (line-count source))))

(defn slice
  "Lines `start`..`end` of `source`, 1-based and both inclusive, rejoined.

   No trailing newline: this is the text OF a region, not a file."
  [source start end]
  (str/join "\n" (subvec (line-vec source) (dec start) end)))

(defn splice
  "Replace lines `from`..`to` of `source` with `text`.

   `from` greater than `to` is an INSERT at that position rather than an
   error, which is what an insert-after needs and what keeps the two
   operations one function.

   The result is newline-terminated iff the input was. A splice that
   normalises the file ending is making an edit nobody asked for, and it turns
   every no-op replace into a diff."
  [source from to text]
  (let [ls (line-vec source)
        head (subvec ls 0 (dec from))
        tail (subvec ls to)
        mid (if (= "" text) [] (str/split-lines text))]
    (cond-> (str/join "\n" (concat head mid tail))
      (newline-terminated? source) (str "\n"))))

(m/=> line-vec [:=> [:cat :string] [:vector :string]])
(m/=> line-count [:=> [:cat :string] nat-int?])
(m/=> newline-terminated? [:=> [:cat :string] :boolean])
(m/=> in-range? [:=> [:cat :string :any] :boolean])
(m/=> slice [:=> [:cat :string pos-int? pos-int?] :string])
(m/=> splice [:=> [:cat :string pos-int? nat-int? :string] :string])
