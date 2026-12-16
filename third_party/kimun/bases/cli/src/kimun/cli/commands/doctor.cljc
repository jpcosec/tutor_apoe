(ns kimun.cli.commands.doctor
  "The `kimun doctor` CLI command: runs unified diagnostics over declarations,
   anchors, packages, include boundary, models/SCXML/types, Markdown links, and
   generated documents, classifying findings into `expected | repairable | error`."
  (:require [kimun.out.interface.out :as out]
            [kimun.base.interface.err :as err]
            [kimun.ops.interface.doctor :as doctor]))

(def spec
  "Options of the `doctor` group (merged by `kimun.cli.main`)."
  {:strict {:desc "Fail with exit code 3 when repairable findings are present" :coerce :boolean}
   :only {:ref "SEVERITY" :desc "Filter findings to expected, repairable, or error"}
   :compact {:desc "Compact .kimun/datalevin LMDB store into a clean v3 layout" :coerce :boolean}})

(defn dispatch
  "Runs `kimun doctor [run|check] [--strict] [--only expected|repairable|error] [--compact]`."
  [sub args opts {:keys [cwd]}]
  (when (and (some? sub) (not (#{"run" "check"} sub)))
    (err/raise :cli/usage
               (str "unknown subcommand `doctor " sub "`; omit subcommand or pass `check`")
               {:group "doctor" :subcommand sub}))
  (when (seq args)
    (err/raise :cli/usage "`doctor` takes no positional arguments" {:group "doctor" :args args}))
  (let [rep (doctor/diagnose (or cwd ".") (cond-> {}
                                           (:only opts) (assoc :only (:only opts))
                                           (:compact opts) (assoc :compact true)))
        {:keys [error repairable]} (:summary rep)
        fail? (or (pos? error) (and (:strict opts) (pos? repairable)))]
    (if fail?
      (out/failure :doctor/failed
                   (str "doctor found " error " error(s) and " repairable " repairable issue(s)")
                   rep
                   3)
      (out/ok "doctor" {:data rep}))))
