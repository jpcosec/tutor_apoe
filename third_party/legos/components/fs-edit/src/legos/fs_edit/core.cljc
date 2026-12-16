(ns legos.fs-edit.core
  "El lego `fs.edit` {path, edits [{old new}], replace-all?}: delega en
   `edit-file!` de Kimun (K3), que busca cada `old` en el original (exacto y,
   si no, con respaldos de lineas recortadas, espacios, indentacion y comillas),
   exige que sea unico (o `replace-all`), sin solapes y sin spans muy mayores, y
   es atomico. El archivo debe haberse leido en el turno: el hash de esa lectura
   es el `:expected-hash`. Devuelve el diff, cuantos reemplazos y que matcher uso
   cada edit; la escritura pasa por el embudo K1 (actividad reversible).
   Aqui solo se repara la forma de los argumentos y se traducen los puertos."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [legos.world.interface :as world]
            [legos.fs-edit.edit :as edit]
            [legos.kit.interface :as kit]
            [legos.output.interface :as output]))

(defn execute
  "Edits an existing file through Kimun's `edit-file!` and returns its diff, the replacements and the matcher of each edit."
  [ctx inputs]
  (let [path (kit/getk inputs "path")
        _ (when (str/blank? (str path)) (kit/fail! :legos.fs/bad-path "fs.edit needs a path" {}))
        rp (world/resolve-path ctx path)
        {:keys [edits replace-all?]} (edit/repair-args inputs)]
    (when-not (fs/regular-file? (:abs rp))
      (kit/fail! :legos.fs/not-found (str "no such file: " path ". fs.edit changes existing files; use fs.write to create one")
             {:path path}))
    (kit/with-file-lock (:abs rp)
      (fn []
        (kit/require-read! ctx rp)
        (let [expected (get (some-> (:read-hashes ctx) deref) (:abs rp))
              r (kit/edit-file! ctx "piece.fs-edit" "fs.edit" path
                                (mapv #(assoc % :replace-all? replace-all?) edits) expected)]
          (kit/remember! ctx (:abs rp))
          {"path" (:path r) "diff" (:text (output/overflow! (:diff r) {})) "replacements" (:replacements r)
           "matchers" (mapv name (:matchers r))
           "effect" (or (get-in r [:activity :id]) "")})))))
