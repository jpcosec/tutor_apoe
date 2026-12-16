(ns legos.knowledge-read.core
  "El lego `knowledge.read`: leer un termino objetivo del grafo vivo de
   `ctx :world` devuelve toda proposicion que lo toca."
  (:require [legos.world.interface :as world]))

(defn execute
  "Every proposition touching `target` in the live graph of `(:world ctx)`."
  [ctx {:keys [target]}]
  (let [props (world/about (:world ctx) target)]
    {:reference target
     :outcome (if (seq props) "unico" "missing")
     :documents props}))
