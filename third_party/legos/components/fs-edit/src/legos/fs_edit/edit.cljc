(ns legos.fs-edit.edit
  "Reparacion de los argumentos de `fs.edit`: el agente manda JSON a veces mal
   formado (edits como texto, un objeto suelto, old/new al tope). Es solo la
   forma de la entrada; buscar, desambiguar y aplicar los reemplazos es
   `edit-file!` de Kimun (K3)."
  (:require [cheshire.core :as json]))

(defn- fail! [msg data]
  (throw (ex-info msg (assoc data :type :legos.fs/edit-failed))))

(defn- getk [m & ks]
  (some (fn [k] (let [v (get m k)] (if (some? v) v (get m (keyword k))))) ks))

(defn repair-args
  "Normalizes malformed edit arguments into `{:edits [{:old :new}] :replace-all?}`:
   `edits` as a JSON string, a lone map, or `old`/`new` at the top level."
  [inputs]
  (let [raw (getk inputs "edits")
        raw (if (string? raw)
              (try (json/parse-string raw) (catch Exception _ (fail! "edits is a string that is not valid JSON; pass a list of {old, new}" {})))
              raw)
        raw (cond (map? raw) [raw]
                  (sequential? raw) (vec raw)
                  (and (nil? raw) (some? (getk inputs "old" "oldText" "old_string")))
                  [{"old" (getk inputs "old" "oldText" "old_string")
                    "new" (getk inputs "new" "newText" "new_string")}]
                  :else nil)]
    (when-not (seq raw)
      (fail! "edit needs edits: a non-empty list of {old, new}" {}))
    {:edits (mapv (fn [e]
                    (let [o (getk e "old" "oldText" "old_string")
                          n (getk e "new" "newText" "new_string")]
                      (when-not (string? o) (fail! "every edit needs a string old" {}))
                      (when-not (string? n) (fail! "every edit needs a string new" {}))
                      {:old o :new n}))
                  raw)
     :replace-all? (boolean (getk inputs "replace-all" "replace_all"))}))
