;; Corre la eval de legos (legos.eval.core/run-cli) sobre este proyecto:
;; bb eval --provider deepseek --model deepseek-flash [--tasks kimun/eval/tasks.edn]
;; El classpath lo arma la tarea `eval` de bb.edn (kimun y legos vendorizados
;; en third_party/ + pieza propia; override de desarrollo: $LEGOS_ROOT).
(require '[legos.eval.core])

(System/exit (legos.eval.core/run-cli *command-line-args*))
