(ns legos.fs-grep.core
  "El lego `fs.grep` {pattern, path?, glob?, ignore-case?, literal?, context?,
   limit?=100}: coincidencias `{path line text}` sobre el grep de Kimun (K2,
   `kimun.ops.interface.sdk.grep/grep-project`: Clojure puro, solo lectura,
   respeta .gitignore y salta binarios). Aqui solo se resuelve el camino, se
   cortan las lineas largas y se arma el presupuesto de salida."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [kimun.ops.interface.sdk.grep :as kgrep]
            [legos.world.interface :as world]
            [legos.kit.interface :as kit]
            [legos.output.interface :as output]))

(defn- truthy [inputs k] (let [v (kit/getk inputs k)] (or (true? v) (= "true" v))))

(defn execute
  "Kimun grep matches as `{path line text}` with count and truncation."
  [ctx inputs]
  (let [env (assoc ctx :piece-id "piece.fs-grep")
        pattern (kit/getk inputs "pattern")
        _ (when (str/blank? (str pattern)) (kit/fail! :legos.fs/bad-pattern "fs.grep needs a pattern" {}))
        rp (world/resolve-path env (or (kit/getk inputs "path") "."))
        limit (max 1 (kit/num-input inputs "limit" 100))
        context (kit/num-input inputs "context" 0)
        glob (str (kit/getk inputs "glob"))
        target (:abs rp)
        file? (fs/regular-file? target)
        search-root (str (if file? (fs/parent target) target))
        root (str (:abs (world/resolve-path env ".")))
        globs (cond file? [(str (fs/file-name target))] (not (str/blank? glob)) [glob])
        r (try (kgrep/grep-project search-root pattern
                                   (cond-> {:limit limit
                                            :literal (truthy inputs "literal")
                                            :ignore-case (truthy inputs "ignore-case")}
                                     (pos? context) (assoc :context context)
                                     globs (assoc :glob globs)))
               (catch clojure.lang.ExceptionInfo e
                 (kit/fail! :legos.fs/grep-failed (str "grep failed: " (ex-message e)) {:pattern pattern})))
        prefix (let [rel (str (fs/relativize root search-root))] (if (str/blank? rel) "" (str rel "/")))
        row (fn [{:keys [path line text before after]}]
              (cond-> {:path (str prefix path)
                       :line line
                       :text (output/truncate-line text)}
                (seq before) (assoc :before (mapv output/truncate-line before))
                (seq after) (assoc :after (mapv output/truncate-line after))))
        matches (mapv row (take limit (:matches r)))]
    (cond-> {"matches" matches "count" (count matches)}
      (:truncated r) (assoc "truncated" {:shown [1 limit]
                                         :next "Narrow pattern, path or glob to see the rest"}))))
