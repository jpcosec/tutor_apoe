(ns kimun.ops.stores
  "The pointer `.kimun/seen.edn` (\"looked up to this commit\") and what git says changed since it, with the anchors of each changed path from a read-only session. Storeless."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [kimun.base.interface.err :as err]
            [kimun.ports.interface.git :as git]
            [kimun.ports.interface.seen :as seen]
            [kimun.declare.interface.authoring :as authoring]
            [kimun.session.interface.session :as session]
            [kimun.ops.plugins :as plugins]))

(defn seen-dir
  "Resolves the directory holding `seen.edn` (`--store` if provided, else `<root>/.kimun`)."
  [root opts env]
  (let [s (or (:store opts) (get env "KIMUN_STORE"))]
    (str (if (and (string? s) (not (str/blank? s)))
           (fs/normalize (fs/absolutize s))
           (fs/path root ".kimun")))))

(defn eval-ro
  "Opens a read-only in-memory project session at `root`, evaluates `forms`, and
   returns the vector of unwrapped `:value`s."
  [root & forms]
  (plugins/with-project-session
   (str root)
   {:memory true :read-only true}
   (fn [{:keys [session]}]
     (mapv #(:value (session/eval! session %)) forms))))

(defn changed-data
  "Computes git-changed paths since `sha` (or pointer) and fetches `(anchors {:path p :since sha})`
   per changed path via SDK. Returns `{:since sha :files [{:path p :anchors rows}] ...}`."
  [root sdir since]
  (let [pointer (if since (seen/raw sdir) (seen/read-pointer sdir root))
        _ (when-not (or since pointer)
            (err/raise :cli/usage
                       "no pointer yet: pass --since COMMIT, or create the pointer with `stores seen --set HEAD`"
                       {:group "stores" :subcommand "changed"}))
        sha (git/resolve-commit root (or since pointer))
        head (git/repo-head root)
        git-rows (git/changed-since root sha [".kimun"])
        paths (->> (mapcat (juxt :path :from) git-rows)
                   (remove #(or (nil? %) (str/blank? %)))
                   distinct
                   sort
                   vec)
        file-entries (if (empty? paths)
                       []
                       (plugins/with-project-session
                        (str root)
                        {:memory true :read-only true}
                        (fn [{:keys [session]}]
                          (mapv (fn [p]
                                  {:path p
                                   :anchors (:value (session/eval! session (list 'anchors {:path p :since sha})))})
                                paths))))]
    (cond-> {:since sha
             :head head
             :dirty (boolean (seq (git/changed-since root head [".kimun"])))
             :files file-entries}
      (some? pointer) (assoc :pointer pointer))))

(defn safe-git-changed
  "Best-effort `changed-data` relative to pointer or HEAD when inside a git repo; nil otherwise."
  [root sdir]
  (try
    (when (or (seen/raw sdir) (git/repo-head root))
      (changed-data root sdir (when-not (seen/raw sdir) "HEAD")))
    (catch clojure.lang.ExceptionInfo _ nil)))

(defn pointer
  "The pointer under `sdir` against git HEAD of `root`: `{:commit :head :behind}`
   (`:commit` absent when there is no pointer yet)."
  [root sdir]
  (let [head (git/repo-head root)
        c (seen/read-pointer sdir root)]
    (cond-> {:head head :behind (and (some? c) (not= c head))}
      (some? c) (assoc :commit c))))

(defn set-pointer!
  "Moves the pointer under `sdir` to `target` (a commit; nil: HEAD), atomically.
   `{:previous :commit :head :behind}`."
  [root sdir target]
  (let [head (git/repo-head root)
        previous (seen/raw sdir)
        sha (git/resolve-commit root (or target head))]
    (fs/create-dirs sdir)
    (seen/write-pointer! sdir sha)
    (cond-> {:commit sha :head head :behind (not= sha head)}
      (some? previous) (assoc :previous previous))))

(defn write-project-file!
  "Writes `content` to `rel` under `root`, confined: a path that leaves the project, an absolute
   path, a `.git`/`.kimun` segment or a directory is `path/forbidden`/`path/not-a-file`
   (`authoring/safe-project-path`). Returns
   `rel` as it was normalized, relative to `root`."
  [root rel content]
  (let [{:keys [abs rel]} (authoring/safe-project-path root rel {:must-exist? false})]
    (when (fs/directory? abs)
      ;; a directory is not a file: saying so is the caller's answer, not an unexpected failure
      (err/raise :path/not-a-file (str rel " is a directory, not a file to write") {:path rel}))
    (fs/create-dirs (fs/parent abs))
    (spit (str abs) content)
    rel))
