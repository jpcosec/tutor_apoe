(ns legos.fs-write.core
  "El lego `fs.write` {path, content}: crea o reemplaza un archivo (crea los
   padres); un archivo existente debe haberse leido en el turno. La escritura
   pasa por Kimun (K1) con `:group` = id del turno: queda una actividad y se
   revierte con `effect.undo`."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [legos.world.interface :as world]
            [legos.kit.interface :as kit]))

(defn execute
  "Creates or replaces a file, leaving a reversible effect."
  [ctx inputs]
  (let [path (kit/getk inputs "path") content (kit/getk inputs "content")
        _ (when (or (str/blank? (str path)) (not (string? content)))
            (kit/fail! :legos.fs/bad-write "fs.write needs a path and a string content" {}))
        rp (world/resolve-path ctx path)
        created? (not (fs/regular-file? (:abs rp)))]
    (kit/with-file-lock (:abs rp)
      (fn []
        (kit/require-read! ctx rp)
        (let [r (kit/write-file! ctx "piece.fs-write" "fs.write" path content)]
          (kit/remember! ctx (:abs rp))
          {"path" (:path r) "bytes" (:bytes r) "created" created?
           "effect" (or (get-in r [:activity :id]) "")})))))
