(ns kimun.ops.pod
  "The `kimun pod` operations (docs/v2/06 §pod, docs/v2/08 §4): where the
   tree-sitter pod resolves through the lookup of
   `kimun.ports.interface.treesitter` (`$KIMUN_POD` → user cache → checkout
   dev build → bundle `lib/`), and installing it into the user cache from
   the GitHub release. This thin ring-3 wrapper is what the CLI face calls;
   a project that vendors kimun may also call
   `kimun.ports.interface.treesitter/install-pod!` directly from its own
   `bb` task."
  (:require [kimun.ports.interface.treesitter :as ts]))

(defn resolved-pod
  "The pod the lookup resolves for `opts` (see
   `kimun.ports.interface.treesitter/resolved-pod`): the winning entry's
   `:path` and `:source`, every candidate looked at, the kimun version and
   the platform."
  ([] (resolved-pod {}))
  ([opts] (ts/resolved-pod opts)))

(defn install-pod!
  "Downloads, verifies and installs the tree-sitter pod of `opts`' release
   into the user cache (see `kimun.ports.interface.treesitter/install-pod!`)."
  ([] (install-pod! {}))
  ([opts] (ts/install-pod! opts)))
