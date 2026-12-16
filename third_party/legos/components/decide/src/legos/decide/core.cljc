(ns legos.decide.core
  "El lego `decide`: propone una unica decision tipada a partir de la vista
   documental del turno. El decisor concreto (driver de prompt JSON o sexpr)
   llega en `ctx :driver`; este lego no sabe cual es.")

(defn execute
  "Calls the driver of `ctx` with the turn `view` and returns its decision."
  [ctx view]
  ((:driver ctx) view))
