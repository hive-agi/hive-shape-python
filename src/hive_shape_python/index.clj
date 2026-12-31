;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.index
  "A whole module root -> its declarations and relations, as an IndexAnswer.

   The capability that makes this tier an ANALYZER rather than only an editor:
   a consumer indexing a polyglot repository plugs the tier in beside its
   generic engine and tells the engine to leave `.py` files alone.

   ## The id carries the container chain

   Python has no receiver syntax. A method is namespaced by the class that
   declares it, and nesting is arbitrarily deep, so an id is
   `module/Outer.Inner.method`. An id that could not spell the chain would
   MISDIRECT an edge onto a same-named sibling, and a wrong edge is less
   legible than an absent one. That is the Zig tier's measured lesson applied
   before it could be repeated.

   ## What the edges are worth

   A callee is resolved the way Python resolves it: a local binding shadows
   everything, then a declaration this same answer reported, then the file's
   IMPORT TABLE, then a builtin. `osp.join` is an edge to `os.path/join` and
   `len` is an edge to `builtins/len`, rather than to a member of whichever
   module happened to call them. Relative imports resolve against the package
   the importing module lives in, so `from .other import helper` reaches
   `probe.other/helper`.

   Every edge carries `:confidence`: 1.0 for a declaration this answer
   reported, 0.9 through an import alias or a builtin, 0.8 one hop up an
   inheritance chain declared here, 0.2-0.3 for a name nothing in the file
   explains. Stated on every edge rather than implied, so a consumer can
   threshold instead of guessing.

   A target the tier could not place is answered UNQUALIFIED, carrying no
   `/`. Since every node id contains one, such a target can never join onto a
   node by accident. Pinning it to the current module instead -- which is what
   this did before there was an import table -- both misdirects the edge and
   collides with a declaration the module may legitimately gain later.

   Every edge's `:from` is a node this answer reported, which is the law; a
   `:to` may legitimately point outside."
  (:require [hive-shape-python.bridge :as bridge]
            [hive-shape-python.promote :as promote]
            [malli.core :as m]))

(defn index-module
  "Index `root`. -> IndexAnswer | {:error ... :reason ...}.

   `opts` `{:probe? true}` answers `{:available? bool}` and indexes NOTHING.
   The probe is what a scan runs across every candidate tier before choosing
   one, so it must not cost a walk of the tree."
  [root opts]
  (if (:probe? opts)
    {:available? (bridge/available?)}
    (let [a (bridge/ask :index {:root root})]
      (if (bridge/failed? a) a (promote/index-answer a)))))

(m/=> index-module [:=> [:cat :string [:maybe :map]] :map])
