(ns legos.fs-list.core
  "El lego `fs.list` {path?='.', pattern?, limit?=500}: entradas de un directorio
   (`/` marca directorios) o todo archivo que calza un glob debajo. Respeta `.gitignore`
   con la lista de archivos de Kimun (`kimun.ops.interface.plugins/repo-files`)."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [kimun.ops.interface.plugins :as plugins]
            [legos.world.interface :as world]
            [legos.kit.interface :as kit]))

(defn- glob-matcher
  "A fn over root-relative paths for a glob; without `/` the glob matches at any depth."
  [pattern]
  (let [mk #(.getPathMatcher (java.nio.file.FileSystems/getDefault) (str "glob:" %))
        deep (mk (if (str/includes? pattern "/") pattern (str "**/" pattern)))
        flat (mk pattern)]
    (fn [rel] (let [p (java.nio.file.Paths/get rel (make-array String 0))]
                (boolean (or (.matches flat p) (.matches deep p)))))))

(defn execute
  "Lists a directory or the files matching a glob below it, respecting .gitignore in a git repo."
  [ctx inputs]
  (let [env (assoc ctx :piece-id "piece.fs-list")
        path (or (kit/getk inputs "path") ".")
        rp (world/resolve-path env (if (str/blank? (str path)) "." path))
        abs (:abs rp)
        pattern (kit/getk inputs "pattern")
        limit (max 1 (kit/num-input inputs "limit" 500))]
    (when-not (fs/directory? abs)
      (kit/fail! :legos.fs/not-found (str "no such directory: " path) {:path path}))
    (let [files (plugins/repo-files abs)
          entries (if (str/blank? (str pattern))
                    (->> files
                         (map #(let [[a & more] (str/split % #"/")] (if (seq more) (str a "/") a)))
                         distinct sort vec)
                    (let [m (glob-matcher pattern)] (->> files (filter m) sort vec)))
          total (count entries)]
      (cond-> {"entries" (vec (take limit entries)) "total" total}
        (> total limit) (assoc "truncated" {:shown [1 limit] :total total
                                            :next (str "Narrow with pattern, or raise limit above " limit)})))))
