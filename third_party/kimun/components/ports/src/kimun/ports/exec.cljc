(ns kimun.ports.exec
  "Port through which the kernel runs what a hook carries
   (docs/v2/principios.md, Acción; SLDB spec abiertos/hooks.md, Definición:
   \"hace correr lo ejecutable por Puertos\"). The kernel never evaluates code
   itself: `kimun.kernel.action.hooks/run!` receives an `Executor` and calls
   it. Where and how the code runs (today the isolated sci of the declarations,
   `kimun.ops.sdk/session-executor`) is the adapter's business.")

(defprotocol Executor
  "Runs the executable part of a declared hook."
  (execute [this hook ctx]
    "Runs `hook` (the descriptor `kimun.kernel.graph.db/hooks` returns, whose
     spec has no `:run`) on the map `ctx` (`:event`, `:subject`, `:db-summary`,
     `:text`, `:certainty`) and returns what its code returned, unchecked."))
