(ns legos.fs-delete.core
  "El lego `fs.delete` {path}: borra un archivo por Kimun (K1, `:group` = id del
   turno); la actividad guarda su contenido, asi que `effect.undo` lo restaura."
  (:require [clojure.string :as str]
            [legos.kit.interface :as kit]))

(defn execute
  "Removes a file through Kimun; its activity keeps the content so `effect.undo` restores it."
  [ctx inputs]
  (let [path (kit/getk inputs "path")
        _ (when (str/blank? (str path)) (kit/fail! :legos.fs/bad-path "fs.delete needs a path" {}))
        r (kit/delete-file! ctx "piece.fs-delete" "fs.delete" path)]
    (kit/remember! ctx (:abs r))
    {"path" (:path r) "effect" (or (get-in r [:activity :id]) "")}))
