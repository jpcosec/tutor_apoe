(ns kimun.cli.commands.pdf
  "The `kimun pdf` group: PDF extraction as a derived projection (the work
   is `kimun.ops.interface.pdf`; this namespace is the face — envelope,
   usage). `pdf blocks FILE` extracts without writing; `pdf ingest FILE
   [--dir DIR]` writes `<name>.pdf.md` next to FILE (or under DIR) through
   the activity funnel. The PDF stays the authority and is never modified."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [kimun.cli.args :as args]
            [kimun.ops.interface.pdf :as ops-pdf]
            [kimun.out.interface.out :as out]))

(defn- one-file!
  "The single FILE positional of `sub`, or a `:cli/usage` error."
  [sub args]
  (when-not (and (= 1 (count args)) (not (str/blank? (first args))))
    (args/usage! "pdf" sub (str "`kimun pdf " sub "` needs exactly one FILE") {:args (vec args)}))
  (first args))

(defn- absolutize
  "`file` against the command's cwd (`ctx` `:cwd`) when it is relative."
  [ctx file]
  (if (fs/absolute? file)
    (str file)
    (str (fs/path (or (:cwd ctx) ".") file))))

(defn- blocks-cmd
  "`pdf blocks FILE`: extract and answer the blocks; writes nothing."
  [args _opts ctx]
  (out/ok "pdf blocks" {:data (ops-pdf/blocks (absolutize ctx (one-file! "blocks" args)))}))

(defn- ingest-cmd
  "`pdf ingest FILE [--dir DIR]`: extract and write `<name>.pdf.md`."
  [args opts ctx]
  (let [f (absolutize ctx (one-file! "ingest" args))]
    (out/ok "pdf ingest"
            {:data (if (:dir opts)
                     (ops-pdf/ingest! f :out-dir (absolutize ctx (:dir opts)))
                     (ops-pdf/ingest! f))})))

(defn dispatch
  "Runs `kimun pdf blocks FILE` or `kimun pdf ingest FILE [--dir DIR]`."
  [sub args opts ctx]
  (case sub
    "blocks" (blocks-cmd args opts ctx)
    "ingest" (ingest-cmd args opts ctx)
    (args/usage! "pdf" sub (str "unknown subcommand `pdf " (or sub "") "`; use `pdf blocks FILE` or `pdf ingest FILE [--dir DIR]`")
                 {:subcommand sub})))
