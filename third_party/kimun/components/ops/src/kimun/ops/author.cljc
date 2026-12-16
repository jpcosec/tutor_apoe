(ns kimun.ops.author
  "Who writes through an entry of kimun (docs/v2/principios.md, principle 6: what kimun writes
   for an entry carries an explicit author) and when: the author resolved from the environment
   and git, and the current instant as ISO-8601 text."
  (:require [clojure.string :as str]
            [kimun.ports.interface.git :as git]))

(defn resolve-author
  "The author of a write: `by` when it is a non-blank string, else `KIMUN_AUTHOR` of the
   environment map `env`, else `git config user.name` seen from `dir`, else `fallback` (the
   name of the entry, e.g. `\"kimun-cli\"`)."
  [by env dir fallback]
  (let [given (fn [s] (when (and (string? s) (not (str/blank? s))) (str/trim s)))]
    (or (given by)
        (given (get env "KIMUN_AUTHOR"))
        (when dir (git/user-name dir))
        fallback)))

(defn now-iso
  "The current instant as ISO-8601 UTC text to the second: `2026-11-28T10:00:00Z`."
  []
  (str (.truncatedTo (java.time.Instant/now) java.time.temporal.ChronoUnit/SECONDS)))
