(ns kimun.cli.commands.edit
  "The `kimun edit` command (K3): apply exact replacements to an existing
   file through the SDK `edit-file!` — `kimun edit FILE --edits EDN|-f FILE
   --expected-hash H [--actor A] [--reason R] [--group G]`. The edits are
   read as EDN (inline or from a file), matched against one snapshot with
   the legos fallbacks, and written through the provenance funnel, so the
   edit is an activity and `history revert` undoes it. A missing hash is
   usage; a stale one is `authoring/conflict` (exit 4) and nothing is
   written, like every other edit failure."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [kimun.cli.args :as cli-args]
            [kimun.ops.interface.plugins :as plugins]
            [kimun.out.interface.out :as out]))

(def usage
  "Usage lines of the `edit` command."
  ["kimun edit FILE --edits EDN --expected-hash H   apply [{:old :new}] replacements atomically (activity recorded, revertable)"
   "kimun edit FILE -f EDN-FILE --expected-hash H   the edits read from a file"])

(def spec
  "Options of the `edit` group (merged by `kimun.cli.main`)."
  {:edits         {:ref "EDN" :desc "edit: EDN list of {:old s :new s :replace-all? bool} maps"}
   :expected-hash {:ref "H" :desc "edit: required sha256 of the file as read (:content-hash of decompose-doc)"}})

(defn- usage! [message data]
  (cli-args/usage! "edit" nil message data))

(defn- read-edits [opts cwd]
  (let [inline (:edits opts)
        file (or (:file opts) (:f opts))]
    (cond
      (and (some? inline) (some? file))
      (usage! "`edit` takes --edits EDN or -f FILE, not both" {:opts (select-keys opts [:edits :file :f])})

      (some? inline)
      (try (edn/read-string (str inline))
           (catch Throwable e
             (usage! (str "--edits is not valid EDN: " (ex-message e)) {})))

      (some? file)
      (let [p (let [raw (fs/path (str file))]
                (if (fs/absolute? raw) raw (fs/path cwd raw)))]
        (when-not (fs/regular-file? p)
          (usage! (str "edits file not found: " file) {:file (str file)}))
        (try (edn/read-string (slurp (str p)))
             (catch Throwable e
               (usage! (str "edits file is not valid EDN: " (ex-message e)) {:file (str file)}))))

      :else
      (usage! "`edit` needs --edits EDN or -f FILE" {}))))

(defn dispatch
  "Runs `kimun edit FILE --edits EDN|-f FILE --expected-hash H`: `sub` is the
   file (the first positional), evaluated as one SDK `(edit-file! ...)` call
   so declarations check, before-write hooks and the funnel all apply."
  [sub args opts {:keys [cwd]}]
  (when-not (and (string? sub) (not (str/blank? sub)))
    (usage! "`kimun edit` needs a FILE" {:args (vec args)}))
  (when (seq args)
    (usage! "`kimun edit` takes exactly one FILE" {:args (vec args)}))
  (when (str/blank? (str (:expected-hash opts)))
    (usage! "`edit` needs --expected-hash H (the :content-hash of the file as read)" {}))
  (let [cwd (or cwd ".")
        edits (read-edits opts cwd)
        eopts (cond-> {:expected-hash (str (:expected-hash opts))}
                (:actor opts) (assoc :actor (str (:actor opts)))
                (:reason opts) (assoc :reason (str (:reason opts)))
                (:group opts) (assoc :group (str (:group opts))))
        code (str "(edit-file! " (pr-str (str sub)) " " (pr-str edits) " " (pr-str eopts) ")")
        env (plugins/eval-command [code]
                                  (select-keys opts [:memory :datalevin :engine :tolerant :no-reading])
                                  {:cwd cwd})]
    (if (:ok env)
      (out/ok "edit" {:data (assoc (:value (:data env))
                                   :root (str (plugins/project-root cwd)))})
      env)))
