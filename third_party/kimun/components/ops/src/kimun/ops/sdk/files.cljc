(ns kimun.ops.sdk.files
  "The project files the Kernel SDK reads: declaration sources (local and pinned by
   `kimun.lock.edn`), a confined reader and the repo file list."
  (:require [babashka.fs :as fs]
            [kimun.ports.interface.git :as git]
            [kimun.declare.interface.authoring :as authoring]
            [kimun.pkg.interface.resolver :as pkg-resolver]))

(defn kimun-files
  "Sorted relative `*.clj` paths under `<root>/kimun/`."
  [root]
  (authoring/declaration-files root))

(defn locked-sources
  "`{:file rel :text}` of the `.clj` entries pinned via `kimun.lock.edn`: what
   `kimun.lib.declare.authoring` needs (`:locked-sources`) to check a declaration."
  [root]
  (mapv (fn [{:keys [abs rel]}] {:file rel :text (slurp (str abs))})
        (pkg-resolver/locked-clj-entries root)))

(defn project-sources
  "Reads `{:file rel :text ...}` for `.clj` entries pinned via `kimun.lock.edn`
   (deduplicated against local files) and all `*.clj` under `<root>/kimun/`."
  [root]
  (let [local-rels (kimun-files root)
        local-reals (into #{}
                          (map (fn [f] (str (fs/real-path (fs/path root f)))))
                          local-rels)
        locked-items (->> (pkg-resolver/locked-clj-entries root)
                          (remove #(contains? local-reals (:real %))))]
    (into (mapv (fn [{:keys [abs rel]}]
                  {:file rel :text (slurp (str abs))})
                locked-items)
          (map (fn [f] {:file f :text (slurp (str (fs/path root f)))})
               local-rels))))

(defn project-reader
  "Safe file reader `(fn [rel] text-or-nil)` scoped under `root`."
  [root]
  (fn [rel]
    (try
      (let [{:keys [abs]} (authoring/safe-project-path root rel {:must-exist? true})]
        (slurp (str abs)))
      (catch Exception _
        nil))))

(defn repo-file-list
  "Sorted regular files inside `root`, excluding `.git` and `.kimun`."
  [root]
  (let [candidates (if-let [l (git/list-files root [".kimun"])]
                     l
                     (->> (fs/glob root "**" {:hidden true})
                          (remove #(or (fs/directory? %)
                                       (re-find #"(^|/)(\.git|\.kimun)(/|$)" (str (fs/relativize root %)))))
                          (map #(str (fs/relativize root %)))))]
    (->> candidates
         (map authoring/normalize-rel-path)
         (filter (fn [rel]
                   (try
                     (boolean (:abs (authoring/safe-project-path root rel {:must-exist? true})))
                     (catch Exception _
                       false))))
         distinct
         sort
         vec)))
