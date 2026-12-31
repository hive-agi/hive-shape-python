;; SPDX-License-Identifier: LicenseRef-MITNC-1.1
;; This file is part of hive-shape-python.
;; Copyright (c) 2026 Pedro Gomes Branquinho (BuddhiLW)

(ns hive-shape-python.bridge.port
  "The CPython bridge's ports.

   Protocols only, and no requires: this namespace must load before anything
   that touches a schema registry or shells out, so an AOT compile cannot
   order it wrong.

   `IAstHost` is role-sized. A host that cannot answer simply does not satisfy
   it, and `satisfies?` is the capability probe.")

(defprotocol IAstHost
  "Something that can run one of the helper's ops against CPython.

   ONE method for every op, because every op has the same shape: a keyword
   naming the op and a map of arguments, answering the helper's payload as
   data. Which ops exist is the helper's business rather than the port's, so
   adding an op is not a protocol change and a second adapter does not have to
   be widened to keep up with one.

   A failure is a VALUE carrying `:error`, never a throw. The source being
   analysed is allowed to be broken, and a SyntaxError in someone else's file
   is not exceptional here."
  (available? [host]
    "True iff this host can answer right now. Never throws.")
  (ask [host op req]
    "Run `op` with `req`. -> the op's payload, or a map carrying `:error`."))
