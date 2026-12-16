(ns legos.copy-text.core
  "El lego `copy.text`: devuelve su entrada `text` en el puerto `value`.
   Las entradas llegan con claves string desde drivers JSON y keyword desde sexpr.")

(defn execute
  "Echoes `text` as `value`."
  [_ctx inputs]
  {"value" (or (get inputs "text") (:text inputs))})
