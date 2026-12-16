(ns legos.jev-choose.core
  "El lego `jev.choose`: la eleccion acotada de Jev. Usa `ctx :jev-fn`; si no
   hay, el Jev real de TypeSafe cuando hay clave, y si no el driver LLM acotado
   sobre `ctx :llm-fn`."
  (:require [legos.drivers.interface :as drivers]
            [legos.jev.interface :as jev]))

(defn execute
  "Runs the bounded choice of `policy` over `decision`."
  [ctx {:keys [policy decision]}]
  (let [f (or (:jev-fn ctx)
              (try (jev/make-typesafe-jev-fn {})
                   (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) _
                     (drivers/make-jev-driver (:llm-fn ctx)))))]
    (f policy decision)))
