(ns kimun.cli.commands.history
  "The `kimun history` command group (K1): `list`, `show` and `revert` over the
   provenance activities every write records (`kimun.ops.activity`). The log
   lives in `refs/kimun/activities` (or `.kimun/activities/` without git), never
   in the working tree."
  (:require [clojure.string :as str]
            [kimun.cli.args :as cli-args]
            [kimun.ops.interface.activity :as activity]
            [kimun.ops.interface.plugins :as plugins]
            [kimun.out.interface.out :as out]))

(def usage
  "Usage lines of the `history` group."
  ["kimun history list [--group G] [--actor A] [--path P] [--since ISO]   the recorded activities, oldest first"
   "kimun history show ID                                                  one activity by id"
   "kimun history revert ID | --group G [--actor A] [--reason R]         revert LIFO (conflict writes nothing)"])

(defn- usage! [sub message data]
  (cli-args/usage! "history" sub (str "`history " sub "` " message) data))

(defn- filters-of [opts]
  (cond-> {}
    (:group opts) (assoc :group (str (:group opts)))
    (:actor opts) (assoc :actor (str (:actor opts)))
    (:path opts) (assoc :path (str (:path opts)))
    (:since opts) (assoc :since (str (:since opts)))))

(defn list-cmd
  "`history list [--group G] [--actor A] [--path P] [--since ISO]`: the activities of the
   project, oldest first, filtered like the SDK `activities`."
  [args opts {:keys [cwd]}]
  (when (seq args)
    (usage! "list" "`history list` takes no arguments" {:args (vec args)}))
  (let [root (str (plugins/project-root (or cwd ".")))
        acts (activity/filter-activities root (filters-of opts))]
    (out/ok "history list" {:data {:root root :count (count acts) :activities acts}})))

(defn show-cmd
  "`history show ID`: one recorded activity."
  [args _opts {:keys [cwd]}]
  (let [id (first args)]
    (when (or (nil? id) (next args))
      (usage! "show" "`history show` needs exactly one ID" {:args (vec args)}))
    (let [root (str (plugins/project-root (or cwd ".")))]
      (try
        (out/ok "history show" {:data {:root root :activity (activity/activity root (str id))}})
        (catch clojure.lang.ExceptionInfo e
          (if (= :write/not-found (:type (ex-data e)))
            (out/failure :write/not-found (ex-message e) {:id (str id)} 1)
            (throw e)))))))

(defn revert-cmd
  "`history revert ID | --group G [--actor A] [--reason R]`: revert LIFO after validating
   every entry (a conflict writes nothing and answers `:write/conflict` with diffs);
   reverting an already-reverted activity answers `:already-reverted`."
  [args opts {:keys [cwd]}]
  (let [id (first args)
        group (:group opts)
        _ (when (or (and id group) (and (not id) (not group)) (next args))
            (usage! "revert" "`history revert` needs an ID or --group G" {:args (vec args)}))
        root (str (plugins/project-root (or cwd ".")))
        target (if group {:group (str group)} (str id))
        res (try
              (activity/revert! root target {:actor (str (or (:actor opts) "kimun-cli"))
                                             :reason (some-> (:reason opts) str)})
              (catch clojure.lang.ExceptionInfo e
                (if (= :write/conflict (:type (ex-data e)))
                  (out/failure :write/conflict (ex-message e) {:conflicts (:conflicts (ex-data e))} 4)
                  (throw e))))]
    (if (false? (:ok res))
      (out/ok "history revert" {:data {:root root
                                       :status (:status res)
                                       :reverted (:reverted res)
                                       :already-reverted (:already-reverted res)
                                       :activity (:activity res)}})
      res)))

(def spec
  "Options of the `history` group."
  {:group {:ref "G" :desc "history: only activities of this group (list filter / revert target)"}
   :actor {:ref "A" :desc "history: only activities by this actor (list filter / revert actor)"}
   :reason {:ref "R" :desc "history revert: reason recorded on the revert activity"}})

(def commands
  "Subcommand name -> handler fn."
  {"list" list-cmd
   "show" show-cmd
   "revert" revert-cmd})

(defn dispatch
  "Runs subcommand `sub` of `history` (`list`, `show` or `revert`)."
  [sub args opts ctx]
  (if-let [f (get commands sub)]
    (f (vec args) opts ctx)
    (out/failure :cli/usage
                 (str (if sub (str "unknown subcommand `history " sub "`") "missing subcommand for `history`")
                      "; expected one of: " (str/join ", " (sort (keys commands))))
                 {:group "history" :subcommand sub :known (vec (sort (keys commands)))}
                 6)))
