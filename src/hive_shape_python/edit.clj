;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.edit
  "Addressing and editing declarations, and the gates that keep an edit honest.

   Every edit is PURE: source text in, candidate source text out. Nothing here
   writes a file, so a caller previews and gates a whole edit before a byte
   lands. The only effect is asking CPython to parse, and that is a question,
   not a change.

   ## The extent is exact, and that removes a whole class of refusal

   Go and Zig resolve a declaration's end by re-reading formatter-clean
   source, so their `verify` cannot tell `the edit produced unclean output`
   from `the input was already unclean` and reports a correct refusal in a way
   that reads as a renderer bug. CPython's parser reports `lineno` and
   `end_lineno` for every declaration, decorators included, so this tier's
   extent is a measurement rather than an inference and that ambiguity does
   not arise.

   ## An edit is a re-indent, not a splice

   Leading whitespace is syntax in Python. A method replaced at column 0
   inside a class body is an IndentationError. Every edit shifts its incoming
   text from its own margin to the anchor's column, and REFUSES by name when
   that shift would move a multi-line string literal, because such a literal
   carries its leading whitespace as content and shifting it edits the string
   rather than the layout."
  (:require [clojure.string :as str]
            [hive-shape-python.bridge :as bridge]
            [hive-shape-python.calc.indent :as indent]
            [hive-shape-python.calc.lines :as lines]
            [hive-shape-python.parse :as parse]
            [hive-shape-python.promote :as promote]
            [hive-shape-python.render :as render]
            [malli.core :as m]))

(defn verify
  "CPython's own syntax gate over `source`. -> {:ok source} | {:error ...}.

   The tier's postcondition. Python ships no canonical formatter, so this
   asks the only authority there is: the parser that will run the code. That
   is a weaker claim than `gofmt`-clean and an honest one, and the module gate
   in `check-module` is where a project's chosen formatter gets its say."
  [source]
  (let [a (bridge/ask :verify {:source source})]
    (if (bridge/failed? a) a {:ok source})))

(defn decl-extent
  "The inclusive line extent of the declaration addressed by `line`.

   -> {:start-line n :end-line n :py/col n} | {:error ... :reason ...}.
   opts `:end-line` is authoritative when supplied, which is how a consumer
   holding an indexed end line avoids a second parse.

   The extent covers the DECORATORS. A replace that left `@property` behind
   would attach it to whatever followed, which is a syntax error the tier
   would have produced itself."
  ([source line] (decl-extent source line {}))
  ([source line opts]
   (let [a (bridge/ask :extent {:source source :line line})]
     (if (bridge/failed? a)
       a
       (let [e (promote/extent a)]
         (if-let [end (:end-line opts)]
           (assoc e :end-line end)
           e))))))

(defn- trim-trailing-newlines
  "Drop trailing newlines only.

   NOT `str/trimr`, which also eats trailing spaces on the last content line
   and would make replacing a declaration by its own text a diff."
  [s]
  (str/replace s #"\n+\z" ""))

(defn- shift
  "`text` moved to column `col`, or a refusal naming why it cannot be.

   The refusal is the interesting half: a multi-line string literal in the
   incoming text carries its own indentation as CONTENT, so a non-zero shift
   would silently change what the program means."
  [text col]
  (let [delta (- col (indent/common-indent text))
        spans (parse/multiline-spans text)
        spans (when (vector? spans) spans)]
    (if (indent/multiline-safe? delta spans)
      (indent/indent-to text col)
      {:error (str "re-indenting by " delta " columns would move a multi-line "
                   "string literal, changing what it contains")
       :reason :indent-would-change-a-literal
       :spans spans})))

(defn replace-decl
  "Replace the declaration at `line` with `new-text`.

   -> {:ok true :source ... :deleted-text ...} | {:error ...}. Pure: the
   caller decides whether the result is ever written."
  ([source line new-text] (replace-decl source line new-text {}))
  ([source line new-text opts]
   (let [e (decl-extent source line opts)]
     (if (:error e)
       e
       (let [{:keys [start-line end-line]} e
             shifted (shift new-text (:py/col e 0))]
         (if (map? shifted)
           shifted
           {:ok true
            :source (lines/splice source start-line end-line
                                  (trim-trailing-newlines shifted))
            :deleted-text (lines/slice source start-line end-line)}))))))

(defn replace-decl-with
  "Render `node` and splice it over the declaration at `line`.

   The composition the edit entry exists for: form data in, edited source
   out, with the node never becoming text in the caller."
  [source line node]
  (let [t (render/render node)]
    (if (string? t)
      (replace-decl source line t)
      t)))

(defn insert-decl-after
  "Insert `new-text` as a declaration after the one at `line`.

   Separated by TWO blank lines at the margin and ONE inside a suite, which is
   what PEP 8 asks for and what a project's formatter will otherwise rewrite.
   The tier does not depend on that formatter, so it may as well emit what the
   formatter would have produced."
  ([source line new-text] (insert-decl-after source line new-text {}))
  ([source line new-text opts]
   (let [e (decl-extent source line opts)]
     (if (:error e)
       e
       (let [col (:py/col e 0)
             shifted (shift new-text col)]
         (if (map? shifted)
           shifted
           {:ok true
            :source (lines/splice source (inc (:end-line e)) (:end-line e)
                                  (str (if (zero? col) "\n\n" "\n")
                                       (trim-trailing-newlines shifted)))}))))))

(defn delete-decl
  "Remove the declaration at `line`, with one adjacent BLANK line.

   The following blank line goes with the declaration when there is one, the
   preceding one when that is blank instead. Taking both would fuse two
   declarations the author separated.

   Each neighbour is checked for blankness rather than assumed. The reference
   tier can assume it, because its grammar separates declarations by exactly
   one blank line; Python does not, and the line before a method is very often
   the `class` header that owns it. Deleting that unchecked removes the class
   and leaves source that still parses, which is the worst kind of wrong: a
   silent, valid, different program.

   REFUSES when the deletion leaves an empty suite. `class C:` with its only
   method removed is an IndentationError, and answering `{:ok true}` with
   source the tier's own verify rejects is worse than saying which case this
   is."
  ([source line] (delete-decl source line {}))
  ([source line opts]
   (let [e (decl-extent source line opts)]
     (if (:error e)
       e
       (let [{:keys [start-line end-line]} e
             ls (lines/line-vec source)
             n (count ls)
             text (lines/slice source start-line end-line)
             follows? (and (< end-line n) (str/blank? (nth ls end-line)))
             precedes? (and (> start-line 1) (str/blank? (nth ls (- start-line 2))))
             from (if (and (not follows?) precedes?) (dec start-line) start-line)
             to (if follows? (inc end-line) end-line)
             candidate (lines/splice source from to "")
             gate (verify candidate)]
         (if (:error gate)
           {:error (str "deleting this declaration leaves source CPython "
                        "rejects, most likely an empty suite: " (:error gate))
            :reason :delete-empties-a-suite}
           {:ok true :source candidate :deleted-text text}))))))

(defn check-module
  "Python's own module gate over `root`, naming the gate that refused.

   `files` is accepted and not used: Python's gates are whole-module (a
   compile sweep, then whichever of ruff and black the project installed), so
   narrowing them to the touched files would report a narrower check than the
   one that ran. The parameter stays because the contract is spelled at that
   arity and a tier that can use it later should not change shape to do so.

   A gate that is not installed is NOT reported as passing. A gate that did
   not run has proven nothing."
  [root files opts]
  (let [a (bridge/ask :check {:root root
                              :skip-tests (boolean (:skip-tests? opts))
                              :files (vec files)})]
    (if (bridge/failed? a) a (promote/check-answer a))))

(m/=> verify [:=> [:cat :string] :map])
(m/=> decl-extent [:function
                   [:=> [:cat :string :any] :map]
                   [:=> [:cat :string :any [:maybe :map]] :map]])
(m/=> replace-decl [:function
                    [:=> [:cat :string :any :string] :map]
                    [:=> [:cat :string :any :string [:maybe :map]] :map]])
(m/=> replace-decl-with [:=> [:cat :string :any :any] :map])
(m/=> insert-decl-after [:function
                         [:=> [:cat :string :any :string] :map]
                         [:=> [:cat :string :any :string [:maybe :map]] :map]])
(m/=> delete-decl [:function
                   [:=> [:cat :string :any] :map]
                   [:=> [:cat :string :any [:maybe :map]] :map]])
(m/=> check-module [:=> [:cat :string [:maybe [:sequential :any]] [:maybe :map]] :map])
