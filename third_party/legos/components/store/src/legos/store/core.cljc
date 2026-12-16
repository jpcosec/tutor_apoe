(ns legos.store.core
  "Store/composer core: typed composition definitions built from catalog manifests, validation
   (names, versions, port compatibility, single incoming edge, acyclicity),
   execution order, and running a validated composition over executable
   pieces. Lego packages are the Kimun package manifests; catalog entries here are plain maps:
   `{:id :version :inputs [{:name :model :direction}] :outputs [...]}`.")

(defn- fail! [type msg data]
  (throw (ex-info msg (assoc data :type type))))

(defn manifest-of
  "Derives a catalog manifest from an executable piece map (the Clojure
   analogue of `manifest_from_piece`): ports keep name + declared `:type`
   as their model. `:version` is the registry entry's, default \"0.1.0\"."
  [piece & [version]]
  {:id (:id piece)
   :version (or version "0.1.0")
   :kind (if (seq (:children piece)) "composition" "tool")
   :inputs (mapv (fn [p] {:name (:name p) :model (:type p) :direction "input"})
                 (:inputs piece))
   :outputs (mapv (fn [p] {:name (:name p) :model (:type p) :direction "output"})
                  (:outputs piece))})

(defn catalog-describe
  "Describes one registry piece (`{:id :promises :inputs :outputs}`) or
   raises `:legos.store/unknown-node`."
  [registry id]
  (let [piece (get registry id)]
    (when-not piece
      (fail! :legos.store/unknown-node (str "unknown node: " id) {:id id}))
    {:id (:id piece)
     :promises (vec (:promises piece))
     :inputs (mapv :name (:inputs piece))
     :outputs (mapv :name (:outputs piece))}))

(defn catalog
  "Every registry node id, sorted (the `list_names` catalogue)."
  [registry]
  (vec (sort (keys registry))))

(declare execution-order)

(defn validate-composition
  "`definition` is `{:id :machine :instances [{:name :lego :version}]
    :connections [{:source :source-port :target :target-port}] :grants {...}}`;
   `inspect-fn` resolves `(inspect-fn lego version)` to a manifest map or
   nil. Returns true when valid; raises `:legos.composition/*` otherwise.
  "
  [{:keys [id instances connections]} inspect-fn]
  (let [names (mapv :name instances)]
    (when (empty? names)
      (fail! :legos.composition/empty "a composition needs at least one instance" {:id id}))
    (when-not (= (count names) (count (set names)))
      (fail! :legos.composition/duplicate-names "instance names must be unique" {:id id}))
    (let [manifests (into {}
                          (for [{:keys [name lego version]} instances]
                            (let [m (inspect-fn lego version)]
                              (when-not m
                                (fail! :legos.composition/unknown-lego
                                       (str "unknown lego: " lego) {:lego lego :version version}))
                              [name m])))]
      (doseq [{:keys [source source-port target target-port]} connections]
        (let [src (get manifests source)
              dst (get manifests target)]
          (when-not (and src dst)
            (fail! :legos.composition/unknown-instance
                   "connection references an unknown instance" {:edge/source source}))
          (let [sp (first (filter #(= source-port (:name %)) (:outputs src)))
                tp (first (filter #(= target-port (:name %)) (:inputs dst)))]
            (when-not (and sp tp)
              (fail! :legos.composition/unknown-port
                     "connection references an unknown port" {:edge (str source "->" target)}))
            (when-not (= (:model sp) (:model tp))
              (fail! :legos.composition/incompatible-ports
                     "connected lego ports require the same model" {:target-port target-port}))
            (when-not (and (= "output" (:direction sp)) (= "input" (:direction tp)))
              (fail! :legos.composition/bad-direction
                     "ports must be listed with their matching direction" {:target-port target-port})))))
      (let [targets (map (fn [{:keys [target target-port]}] [target target-port]) connections)]
        (when-not (= (count targets) (count (set targets)))
          (fail! :legos.composition/duplicate-incoming
                 "an input port can have only one incoming connection" {:id id})))
      (execution-order id instances connections)
      true)))

(defn execution-order
  "Topological order of instance names (declaration order breaks ties).
   Raises `:legos.composition/cycle` on a connection cycle and
   `:legos.composition/unknown-instance` for dangling edges."
  [id instances connections]
  (let [names (mapv :name instances)
        known (set names)
        deps (reduce (fn [acc {:keys [source target]}]
                       (when-not (contains? known source)
                         (fail! :legos.composition/unknown-instance
                                "connection references an unknown instance" {:edge/source source}))
                       (update acc target (fnil conj #{}) source))
                     (into {} (map (fn [n] [n #{}])) names)
                     connections)]
    (loop [remaining (set names) ordered []]
      (if (empty? remaining)
        ordered
        (let [ready (filterv (fn [n] (empty? (clojure.set/intersection (get deps n) remaining)))
                             (filter remaining names))]
          (when (empty? ready)
            (fail! :legos.composition/cycle "composition connections contain a cycle" {:id id}))
          (recur (apply disj remaining ready) (into ordered ready)))))))

(defn boundary-ports
  "Unconnected input/output port names (`\"instance.port\"`) of the
   composition: the composed piece's own ports."
  [{:keys [instances connections]} pieces]
  (let [incoming (set (map (fn [{:keys [target target-port]}] [target target-port]) connections))
        outgoing (set (map (fn [{:keys [source source-port]}] [source source-port]) connections))]
    {:inputs (vec (for [{:keys [name]} instances
                        p (:inputs (get pieces name))
                        :when (not (contains? incoming [name (:name p)]))]
                    (str name "." (:name p))))
     :outputs (vec (for [{:keys [name]} instances
                         p (:outputs (get pieces name))
                         :when (not (contains? outgoing [name (:name p)]))]
                     (str name "." (:name p))))}))

(defn run-composition
  "`pieces` maps instance name -> executable piece (`:execute (fn [ctx inputs] outputs)`).
   `inputs` maps `\"instance.port\"` -> value for boundary inputs. Executes
   in dependency order, wiring connected outputs to inputs, and returns a
   map of boundary output `\"instance.port\"` -> value. A piece raising a
   `legos.*` issue becomes `:legos.composition/child-failure`."
  [{:keys [id instances connections]} pieces inputs]
  (let [order (execution-order id instances connections)
        edges (into {} (map (fn [{:keys [target target-port] :as e}] [[target target-port] e])) connections)
        results (atom {})]
    (doseq [name order]
      (let [piece (get pieces name)
            child-inputs (into {}
                               (for [p (:inputs piece)]
                                 (let [edge (get edges [name (:name p)])]
                                   [(:name p)
                                    (if edge
                                      (get-in @results [(:source edge) (:source-port edge)])
                                      (let [k (str name "." (:name p))]
                                        (if (contains? inputs k)
                                          (get inputs k)
                                          (fail! :legos.composition/missing-input
                                                 (str "missing composition input: " k)
                                                 {:input k}))))])))]
        (try
          (swap! results assoc name ((:execute piece) {} child-inputs))
          (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) e
            (throw (ex-info (str "child lego failed: " name " (" (ex-message e) ")")
                            {:type :legos.composition/child-failure
                             :instance name :cause-type (:type (ex-data e))}))))))
    (let [{:keys [outputs]} (boundary-ports {:instances instances :connections connections} pieces)]
      (into {} (for [k outputs
                     :let [[nm port] (clojure.string/split k #"\." 2)]]
                 [k (get-in @results [nm port])])))))
