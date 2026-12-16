(ns legos.effect-undo.core
  "El lego `effect.undo` {effect | execution}: capa delgada sobre `revert!` de
   Kimun (K1). `{effect id}` es el id de la actividad que devolvio una
   escritura; `{execution e}` es el grupo `e` (todas las escrituras del turno).
   Revierte LIFO; si el estado actual ya no es el que dejo la actividad, Kimun
   responde `:write/conflict` con el diff y no escribe nada; lo ya revertido
   responde `already-reverted`. Lo afirmado en el grafo
   (`knowledge.write`, reflexiones) tambien es una actividad (K5), asi que el mismo
   `revert!` lo quita. Solo se traduce el selector y se refresca el registry."
  (:require [clojure.string :as str]
            [legos.kit.interface :as kit]
            [legos.world.interface :as world]))

(defn- touches-legos?
  "True when an activity entry changed a lego folder or its wiring."
  [paths]
  (boolean (some #(re-find #"^(legos/compositions/|kimun/|kimun\.lock\.edn)" (str %)) paths)))

(defn execute
  "Reverts one activity or a whole execution (Kimun `revert!`), last-in first-out."
  [ctx inputs]
  (let [effect (kit/getk inputs "effect")
        execution (kit/getk inputs "execution")
        target (cond (not (str/blank? (str effect))) (str effect)
                     (not (str/blank? (str execution))) {:group (str execution)}
                     :else (kit/fail! :legos.effects/bad-selector "effect.undo needs effect or execution" {}))
        res (world/revert! (:world ctx) target {:actor "piece.effect-undo" :reason "effect.undo"})
        paths (mapv :path (get-in res [:activity :entries]))]
    (kit/note-activity! ctx (:activity res))
    (doseq [p paths] (kit/remember! ctx (:abs (world/resolve-path ctx p))))
    ;; undoing the folder of a lego (or its wiring) changes the declared pieces: the registry follows
    (when (and (:reload-registry! ctx) (touches-legos? paths))
      ((:reload-registry! ctx)))
    {"undone" (vec (:reverted res))
     "status" (name (:status res))
     "already-reverted" (vec (:already-reverted res))}))
