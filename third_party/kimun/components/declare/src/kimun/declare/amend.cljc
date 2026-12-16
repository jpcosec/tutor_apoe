(ns kimun.declare.amend
  "Pure append-only diagram/declaration amendment builders
   (`task-editar-diagramas-con-notacion-y-que-vuelva-al-grafo`, `00-nucleo §6.4`).
   Never mutates or deletes prior declarations: every redirection, retyping, or
   rename emits a new form carrying `:replaces` and an explicit `:reason`.
   There is no retraction form: taking a proposition out is removing the form
   that declares it from its file (`kimun declare remove --to FILE 'FORM'`), and git
   keeps the history; retraction with dependency maintenance is open
   (docs/v2/14 §5, findings F04/F17)."
  (:require [clojure.string :as str]
            [kimun.base.interface.err :as err]
            [kimun.base.interface.ref :as ref]))

(defn- require-reason!
  "Asserts `reason` is a non-blank string, raising `:amend/no-reason` otherwise."
  [reason]
  (when-not (and (string? reason) (not (str/blank? reason)))
    (err/raise :amend/no-reason "diagram amendments require a non-blank :reason" {:reason reason})))

(defn- require-prop-id!
  "Asserts `prop` has a non-blank `:id`, raising `:amend/bad-proposition` otherwise."
  [prop]
  (when-not (and (map? prop) (string? (:id prop)) (not (str/blank? (:id prop))))
    (err/raise :amend/bad-proposition "amendment target must be a proposition map with string :id" {:prop prop})))

(defn- rel-short
  "Extracts the symbol name portion of a qualified or unqualified relation string."
  [r]
  (let [s (name (if (symbol? r) r (str r)))
        i (str/last-index-of s "/")]
    (if i (subs s (inc i)) s)))

(defn- ref->source
  "Renders an endpoint value `v` (endpoint map, `ref` string, symbol, or literal)
   into Clojure declaration source text."
  [v]
  (cond
    (and (map? v) (contains? v :term))
    (str (:term v))

    (and (map? v) (contains? v :anchor))
    (let [{:keys [path locator]} (:anchor v)]
      (str "(at " (pr-str path) (apply str (map #(str " " (pr-str %)) locator)) ")"))

    (and (map? v) (contains? v :files))
    (str "(files " (pr-str (:files v)) ")")

    (and (string? v)
         (some #(str/starts-with? v %) ["term:" "at:" "files:" "prop:"]))
    (let [m (ref/parse v)]
      (case (:kind m)
        :term (:name m)
        :anchor (str "(at " (pr-str (:path m)) (apply str (map #(str " " (pr-str %)) (:locator m))) ")")
        :files (str "(files " (pr-str (:pattern m)) ")")
        (str "prop:" (:id m))))

    (symbol? v) (str v)
    :else (pr-str v)))

(defn- default-target-file
  "Resolves target declaration file `to` falling back to `prop`'s `:at :file`."
  [prop to]
  (if (and (string? to) (not (str/blank? to)))
    to
    (get-in prop [:at :file])))

(defn redirect-form
  "Builds an append-only replacement form changing endpoints `:a` and/or `:b` of
   `prop`, recording `:replaces (:id prop)` and `:reason`."
  [prop {:keys [a b to]} reason]
  (require-prop-id! prop)
  (require-reason! reason)
  (when (and (nil? a) (nil? b))
    (err/raise :amend/no-change "redirect-form requires at least :a or :b" {:id (:id prop)}))
  (let [rel (rel-short (:r prop))
        a-src (ref->source (or a (:a prop)))
        b-src (ref->source (or b (:b prop)))]
    {:action :redirect
     :to (default-target-file prop to)
     :replaces (:id prop)
     :reason reason
     :form (str "(" rel " " a-src " " b-src ")")}))

(defn retype-form
  "Builds an append-only replacement form changing the relation of `prop` to
   `new-r`, keeping endpoints and recording `:replaces (:id prop)`."
  ([prop new-r reason] (retype-form prop new-r reason nil))
  ([prop new-r reason {:keys [to]}]
   (require-prop-id! prop)
   (require-reason! reason)
   (when (str/blank? (str (or new-r "")))
     (err/raise :amend/bad-relation "retype-form requires a non-blank relation" {:relation new-r}))
   {:action :retype
    :to (default-target-file prop to)
    :replaces (:id prop)
    :relation (str new-r)
    :reason reason
    :form (str "(" (rel-short new-r) " " (ref->source (:a prop)) " " (ref->source (:b prop)) ")")}))

(defn rename-form
  "Builds an append-only replacement form substituting occurrences of endpoint
   `from` with `to-node` on `prop`, recording `:replaces (:id prop)`."
  [prop {:keys [from to-node to]} reason]
  (require-prop-id! prop)
  (require-reason! reason)
  (when (or (nil? from) (nil? to-node))
    (err/raise :amend/no-change "rename-form requires :from and :to-node" {:from from :to-node to-node}))
  (let [swap-end (fn [end]
                   (if (or (= end from)
                           (= (ref/node-id end) (str from))
                           (= (ref/node-id end) (ref/node-id from)))
                     to-node
                     end))
        a' (swap-end (:a prop))
        b' (swap-end (:b prop))]
    (when (and (= a' (:a prop)) (= b' (:b prop)))
      (err/raise :amend/no-change
                 (str "neither endpoint matched " (pr-str from))
                 {:id (:id prop) :from from}))
    {:action :rename
     :to (default-target-file prop to)
     :replaces (:id prop)
     :reason reason
     :form (str "(" (rel-short (:r prop)) " " (ref->source a') " " (ref->source b') ")")}))
