;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.calc.indent
  "Indentation arithmetic. Pure, and the reason this tier is not the Zig one.

   In Go and Zig a declaration can be spliced verbatim: leading whitespace is
   layout, and the formatter puts it back. In Python leading whitespace is
   SYNTAX. A method replaced at column 0 inside a class body is an
   IndentationError, which `verify` then correctly refuses while the caller
   reads the refusal as a renderer bug.

   So an edit is a re-indent, not a splice, and this namespace is the whole of
   that arithmetic: dedent the incoming text to its own margin, then shift it
   to the anchor's column.

   Tabs are not expanded. A file that mixes tabs and spaces is one CPython
   itself rejects (TabError), so normalising them here would be inventing an
   answer for source that has no valid reading."
  (:require [clojure.string :as str]
            [malli.core :as m]))

(defn indent-of
  "How many leading spaces `line` has. A blank line has no indentation to
   speak of, and answers nil rather than 0, so it never drags a common margin
   down to zero."
  [line]
  (when-not (str/blank? line)
    (count (take-while #(= \space %) line))))

(defn common-indent
  "The smallest indentation any non-blank line of `text` carries, or 0.

   Blank lines are ignored rather than counted: a blank line inside a
   declaration is not evidence that the declaration sits at the margin."
  [text]
  (or (some->> (str/split-lines text)
               (keep indent-of)
               seq
               (apply min))
      0))

(defn dedent
  "`text` shifted left to its own margin, so its least-indented line is at 0.

   Blank lines are left exactly as they are. Stripping them to \"\" would be a
   second, unrequested edit, and trailing whitespace is what a formatter gate
   flags."
  [text]
  (let [n (common-indent text)]
    (if (zero? n)
      text
      (->> (str/split-lines text)
           (map (fn [l] (if (str/blank? l) l (subs l (min n (count l))))))
           (str/join "\n")))))

(defn indent-to
  "`text`, dedented, then shifted so its margin sits at `col`.

   IDENTITY when the text already sits at `col`, which is what makes replacing
   a declaration with its own source a no-op, and a no-op replace is the law
   that says an edit can be retried."
  [text col]
  (let [base (dedent text)]
    (if (zero? col)
      base
      (let [pad (apply str (repeat col \space))]
        (->> (str/split-lines base)
             (map (fn [l] (if (str/blank? l) l (str pad l))))
             (str/join "\n"))))))

(defn multiline-safe?
  "True when shifting `text` by `delta` columns cannot change what it MEANS.

   The one case where re-indentation is not layout: a string literal spanning
   lines carries its own leading whitespace as CONTENT, so shifting it edits
   the string. `spans` is the line span of every multi-line literal the parser
   found, so a caller that has already parsed pays nothing to ask.

   Zero delta is always safe, which is why replacing a declaration with its
   own text is never refused."
  [delta spans]
  (or (zero? delta) (empty? spans)))

(m/=> indent-of [:=> [:cat :string] [:maybe nat-int?]])
(m/=> common-indent [:=> [:cat :string] nat-int?])
(m/=> dedent [:=> [:cat :string] :string])
(m/=> indent-to [:=> [:cat :string nat-int?] :string])
(m/=> multiline-safe? [:=> [:cat :int [:maybe [:sequential :any]]] :boolean])
