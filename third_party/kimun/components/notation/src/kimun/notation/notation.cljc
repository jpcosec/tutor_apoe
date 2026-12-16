(ns kimun.notation.notation
  "Notations over views (docs/v2/drafts/diseno-vistas-y-grafo.md §3.3): the
   resolver of spec2viz's notation contract
   (`spec2viz/docs/notation-contract.md` §4-§7, §11, §13) applied to the
   output of `kimun.lib.views.views/view-data`.

   A notation is EDN data: `{:name :title :diagram_type :level :layout
   :markers :glyphs :links :palette?}`. The builtin ones live under
   `resources/kimun/notations/<id>.edn` (the eight of spec2viz plus `mindmap`
   and `hierarchy`); a project notation `kimun/notations/<id>.edn` with the
   same id replaces the builtin. `resolve-view` gives every node the first
   glyph whose `where` holds on its flattened map, every edge the link of its
   relation (exact name first, then the longest dotted ancestor, then `*`),
   and returns the JSON of the contract's §11. Errors: `:notation/unknown`,
   `:notation/invalid` and `:notation/no-glyph` (a node no glyph matches
   aborts the whole render).

   A drawing is a projection (docs/v2/principios.md, principle 2): it says
   with which rules it is made, what it keeps and how that is checked. The
   notation may declare `:projection {:rules :conserves}`; `resolve-view`
   answers `:projection {:rules :conserves :check :measured :lost
   {:skipped-links n :nodes-without-glyph 0}}`, the edges no link draws
   counted (a node without glyph aborts, so that count is always 0)."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [kimun.base.interface.err :as err]
            [kimun.base.interface.ref :as ref]
            [kimun.views.interface.views :as views]))

(def builtin-ids
  "Ids of the builtin notations, in catalog order (a resource directory
   cannot be listed inside a jar, so they are named here)."
  ["activity" "component" "component-view-matrix" "deployment" "reflection"
   "statechart" "uml-class" "uml-sequence" "mindmap" "hierarchy"])

(def any-relation
  "The `relation` of a wildcard link, which draws any relation."
  "*")

;; ---------------------------------------------------------------------------
;; Loading

(defn read-notation
  "Parses notation EDN `text` named `id` (`where` names its origin in
   errors) and checks its shape: a map whose `:glyphs` is a non-empty vector
   of maps with `:id` and `:shape`, and whose `:links` (optional) are maps
   with `:id` and `:relation`, and whose `:projection` (optional) is a map
   with `:rules` a string and `:conserves` `:all` or `:part`. Raises
   `:notation/invalid`."
  [id text where]
  (let [bad (fn [why] (err/raise :notation/invalid (str "notation `" id "` (" where "): " why)
                                 {:notation id :where where}))
        n (err/rescue-any (fn [e] (bad (str "not EDN: " (ex-message e)))) (edn/read-string text))]
    (when-not (map? n) (bad "not a map"))
    (when-not (and (vector? (:glyphs n)) (seq (:glyphs n))
                   (every? #(and (map? %) (:id %) (:shape %)) (:glyphs n)))
      (bad ":glyphs must be a non-empty vector of maps with :id and :shape"))
    (when-not (every? #(and (map? %) (:id %) (:relation %)) (:links n))
      (bad "every link needs :id and :relation"))
    (when-let [p (:projection n)]
      (when-not (and (map? p) (contains? #{nil :all :part} (:conserves p))
                     (or (nil? (:rules p)) (string? (:rules p))))
        (bad ":projection must be a map with :rules a string and :conserves :all or :part")))
    (assoc n :id id)))

(defn builtin
  "The builtin notation `id`, or nil when there is none."
  [id]
  (when-let [r (and (some #{id} builtin-ids) (io/resource (str "kimun/notations/" id ".edn")))]
    (read-notation id (slurp r) "builtin")))

(defn palette
  "The builtin palette `pname` (`resources/kimun/palettes/<pname>.edn`), or
   nil."
  [pname]
  (when-let [r (io/resource (str "kimun/palettes/" pname ".edn"))]
    (edn/read-string (slurp r))))

(defn notation
  "The notation `id`: the project one in `project` (`{id notation}`) or the
   builtin. Raises `:notation/unknown`."
  [project id]
  (let [id (str id)]
    (or (get project id)
        (builtin id)
        (err/raise :notation/unknown (str "no notation named `" id "`")
                   {:notation id :known (vec (sort (distinct (concat builtin-ids (keys project)))))}))))

(defn catalog
  "Every notation available with `project` notations, sorted by id:
   `[{:id :title :diagram_type :level :layout :origin}]`, `:origin` being
   `\"builtin\"` or `\"project\"` (a project notation replaces the builtin of
   the same id)."
  [project]
  (->> (distinct (concat builtin-ids (keys project)))
       (map (fn [id]
              (let [n (notation project id)]
                {:id id
                 :title (str (:title n ""))
                 :diagram_type (str (:diagram_type n ""))
                 :level (str (:level n "types"))
                 :layout (or (:layout n) {:kind "graph"})
                 :origin (if (contains? project id) "project" "builtin")})))
       (sort-by :id)
       vec))

(defn default-id
  "The notation a view spec is drawn with when none is asked: `hierarchy`
   for a `:hierarchy` spec, `component` otherwise."
  [spec]
  (if (contains? spec :hierarchy) "hierarchy" "component"))

;; ---------------------------------------------------------------------------
;; `where` and templates (contract §4)

(defn- field-value
  "The value of field `f` (a string) in flattened map `m`."
  [m f]
  (get m (keyword f)))

(defn- predicate
  "`(fn [m] bool)` for one predicate of a `where`: `has(f)`, `nonempty(f)`
   or `f = \"v\"`. Raises `:notation/invalid` on anything else."
  [expr p]
  (let [p (str/trim p)]
    (if-let [[_ op f] (re-matches #"(has|nonempty)\(\s*([A-Za-z0-9_\-]+)\s*\)" p)]
      (if (= "has" op)
        (fn [m] (some? (field-value m f)))
        (fn [m] (let [v (field-value m f)]
                  (boolean (and (some? v) (not (and (or (string? v) (coll? v)) (empty? v))))))))
      (if-let [[_ f v] (re-matches #"([A-Za-z0-9_\-]+)\s*=\s*\"([^\"]*)\"" p)]
        (fn [m] (let [x (field-value m f)]
                  (and (some? x) (= v (if (keyword? x) (name x) (str x))))))
        (err/raise :notation/invalid (str "unsupported `where` predicate " (pr-str p) " in " (pr-str expr))
                   {:where expr})))))

(defn where-matches?
  "True when `expr` (predicates `has(f)`, `nonempty(f)`, `f = \"v\"` joined
   by ` and `, no parentheses) holds on flattened map `m`; a blank `expr`
   always holds. `has` asks for a non-nil value, `nonempty` for a value that
   is not nil, an empty string or an empty collection."
  [expr m]
  (or (str/blank? expr)
      (every? #((predicate expr %) m) (str/split expr #"\s+and\s+"))))

(defn- lookup-path
  "Dotted path `path` over nested maps `m` (keyword keys); nil when a step
   is missing."
  [m path]
  (reduce (fn [v part] (if (map? v) (get v (keyword part)) (reduced nil)))
          m (str/split path #"\.")))

(defn render-template
  "Template `tpl` with each `{field}` replaced by its value in `flat`
   (`{a.b}` by the dotted path over `raw`); a missing, nil, map or list value
   is empty. Runs of spaces collapse and the result is trimmed."
  ([tpl flat] (render-template tpl flat flat))
  ([tpl flat raw]
   (-> (str/replace (str tpl) #"\{([A-Za-z0-9_.\-]+)\}"
                    (fn [[_ k]]
                      (let [v (if (str/includes? k ".") (lookup-path raw k) (get flat (keyword k)))]
                        (cond (or (nil? v) (coll? v)) ""
                              (keyword? v) (name v)
                              :else (str v)))))
       (str/replace #"[ \t]{2,}" " ")
       str/trim)))

(defn- render-keyword
  "A glyph keyword (`«{kind}»`) rendered as a label; empty when nothing but
   guillemets or brackets is left."
  [tpl flat]
  (let [t (render-template (or tpl "") flat)]
    (if (str/blank? (str/replace t #"[«»<>\s]" "")) "" t)))

;; ---------------------------------------------------------------------------
;; Style (contract §13)

(defn- color
  "`{:light :dark}` of color `c`: a palette token of `tokens`, a `#rrggbb`
   hex (both themes) or a `{:light :dark}` pair of those. Raises
   `:notation/invalid`."
  [tokens c]
  (let [side (fn [x th]
               (cond (and (string? x) (re-matches #"#[0-9a-fA-F]{6}" x)) x
                     (get tokens (keyword (str x))) (get-in tokens [(keyword (str x)) th])
                     :else (err/raise :notation/invalid (str "unknown color " (pr-str x)) {:color c})))]
    (if (map? c)
      (do (when-not (= #{:light :dark} (set (keys c)))
            (err/raise :notation/invalid (str "a color pair has only :light and :dark: " (pr-str c)) {:color c}))
          {:light (side (:light c) :light) :dark (side (:dark c) :dark)})
      {:light (side c :light) :dark (side c :dark)})))

(defn- resolve-style
  "`{:fill :stroke :icon :source}` of a node drawn with glyph `g` whose kind
   is `kind`, under palette `pal` (nil when the notation uses none): the
   glyph's own values, then the palette kind the glyph names, then the
   palette kind of the node. `{}` when no layer defines anything."
  [g kind pal]
  (let [dflt (palette "default")
        tokens (:colors (or pal dflt))
        kinds (:kinds (or pal dflt))
        layers (cond-> [[:glyph (select-keys g [:fill :stroke :icon])]]
                 (:kind g) (conj [:glyph (get kinds (keyword (:kind g)) {})])
                 (and pal (seq kind)) (conj [:palette (get (:kinds pal) (keyword kind) {})]))
        found (keep (fn [p]
                      (when-let [[layer v] (first (filter #(some? (second %))
                                                          (map (fn [[l m]] [l (get m p)]) layers)))]
                        [p layer (if (= :icon p) (str v) (color tokens v))]))
                    [:fill :stroke :icon])]
    (if (seq found)
      (assoc (into {} (map (fn [[p _ v]] [p v])) found)
             :source (into {} (map (fn [[p l _]] [p (name l)])) found))
      {})))

(defn- line-color
  "`{:light :dark}` of the `:color` of link `l`, or nil."
  [l pal]
  (when-let [c (:color l)]
    (color (:colors (or pal (palette "default"))) c)))

;; ---------------------------------------------------------------------------
;; Resolution

(defn- ref-of
  "Canonical form of reference string `s`, or `s` itself when it does not
   parse."
  [s]
  (err/rescue (fn [_] s) (ref/render (ref/parse s))))

(defn- glyph-ref [n g] (str (:id n) "." (:id g)))
(defn- link-ref [n l] (str (:id n) "." (:id l)))

(defn- node-view
  "The §11 node of view entry `node` (flattened as `flat`) under notation
   `n`. Raises `:notation/no-glyph` when no glyph matches."
  [n pal node flat]
  (let [g (or (first (filter #(where-matches? (:where %) flat) (:glyphs n)))
              (err/raise :notation/no-glyph
                         (str "no glyph of notation `" (:id n) "` matches " (pr-str (:id node))
                              " (the last glyph must have no `where`)")
                         {:notation (:id n) :node (:id node)}))]
    {:id (:id node)
     :doc (:id node)
     :element (str (:label node ""))
     :title (str (:label node ""))
     :kind (str (:kind node ""))
     :collection ""
     :data {}
     :types (vec (:types node))
     :parent (:parent node)
     :origin (:origin node)
     :glyph (glyph-ref n g)
     :shape (str (:shape g ""))
     :function (str (:function g ""))
     :label (render-template (if (contains? g :label) (:label g) "{title}") flat node)
     :label_style (str (:label_style g ""))
     :keyword (render-keyword (:keyword g) flat)
     :compartments (vec (for [p (:compartments g)
                              :let [v (lookup-path node p)]
                              :when (not (or (nil? v) (= "" v) (and (coll? v) (empty? v))))]
                          {:path p :items (if (sequential? v) (vec v) [v])}))
     :markers (vec (for [mk (:markers n) :when (where-matches? (:where mk) flat)]
                     {:id (:id mk) :shape (:shape mk)}))
     :refs []
     :style (resolve-style g (str (:kind node "")) pal)}))

(defn- link-for
  "The link of notation `n` that draws relation `r`: the one named exactly
   `r` (qualified) or its name, then the longest dotted ancestor of the
   name, then the wildcard; nil when none."
  [n r]
  (let [by-rel (into {} (map (juxt :relation identity)) (reverse (:links n)))]
    (or (some by-rel (cons r (cons (views/relation-name r) (views/relation-ancestors r))))
        (get by-rel any-relation))))

(defn- link-view
  "The §11 link from `source` to `target` drawn with link `l` of notation
   `n`; `edge` is the view-data edge (nil for a containment from `:parent`)
   and `order` its position."
  [n pal l source target edge order]
  (let [rel (if edge (str (:relation edge)) "contains")
        data (if edge (cond-> {} (:context edge) (assoc :context (:context edge))) {})
        tpl (merge {:relation_type (views/relation-name rel) :notes "" :relation rel :data data}
                   (dissoc edge :relation-ancestors) data)
        nest? (= "nest" (:draw l))]
    {:source source
     :target target
     :relation rel
     :relation_type (views/relation-name rel)
     :link (link-ref n l)
     :doc (:id edge)
     :order (if nest? 0 order)
     :condition ""
     :data data
     :source_label (render-template (:source_label l "") tpl)
     :target_label (render-template (:target_label l "") tpl)
     :draw (str (:draw l "line"))
     :line (str (:line l "solid"))
     :source_end (str (:source_end l "none"))
     :target_end (str (:target_end l "open-arrow"))
     :label (render-template (:label l "") tpl)
     :color (line-color l pal)}))

(def fragment-kinds
  "UML fragment operators; a `group` that starts with one declares its kind."
  #{"alt" "loop" "opt" "par" "break" "critical" "neg" "ref" "seq" "strict"})

(defn fragments
  "One fragment `{:label :kind :group :orders}` per run of consecutive links
   (by `:order`, order 0 excluded) with the same non-blank `[:data :group]`
   (contract §8c)."
  [links]
  (->> (sort-by :order (filter #(pos? (:order % 0)) links))
       (partition-by #(str (get-in % [:data :group] "")))
       (keep (fn [run]
               (let [g (str (get-in (first run) [:data :group] ""))]
                 (when-not (str/blank? g)
                   (let [[head rest-of] (str/split (str/trim g) #"\s+" 2)
                         op? (contains? fragment-kinds (str/lower-case head))]
                     {:label (if op? (str/trim (str rest-of)) (str/trim g))
                      :kind (if op? (str/lower-case head) "group")
                      :group g
                      :orders (mapv :order run)})))))
       vec))

(defn- legend
  "The resolved legend of notation `n` for the §11 `nodes`."
  [n pal nodes]
  {:glyphs (mapv (fn [g] {:glyph (glyph-ref n g) :title (str (:title g "")) :shape (str (:shape g ""))
                          :function (str (:function g "")) :style (resolve-style g "" pal)})
                 (:glyphs n))
   :links (mapv (fn [l] {:link (link-ref n l) :title (str (:title l "")) :relation (:relation l)
                         :draw (str (:draw l "line")) :line (str (:line l "solid"))
                         :source_end (str (:source_end l "none")) :target_end (str (:target_end l "open-arrow"))
                         :color (line-color l pal)})
                (:links n))
   :kinds (->> nodes
               (filter #(and (seq (:kind %)) (some #{"palette"} (vals (get-in % [:style :source])))))
               (map (fn [nd] (merge {:kind (:kind nd)} (dissoc (:style nd) :source)
                                    (select-keys (get-in pal [:kinds (keyword (:kind nd))]) [:shape]))))
               (reduce (fn [acc k] (if (some #(= (:kind k) (:kind %)) acc) acc (conj acc k))) [])
               vec)})

(defn- nests-parents?
  "True when notation `n` turns the `:parent` of view entries into
   containment: it has a `contains` link drawn as nest, or it is `hierarchy`."
  [n]
  (or (= "hierarchy" (:id n))
      (some #(and (= "contains" (:relation %)) (= "nest" (:draw %))) (:links n))))

(defn projection
  "The projection declaration of drawing with notation `n` whose answer
   skipped `skipped` edges: `{:rules :conserves :check :measured :lost
   {:skipped-links :nodes-without-glyph}}`. `:rules` and `:conserves` come
   from the notation's `:projection` (default: the contract sections and the
   notation id, `:part`)."
  [n skipped]
  (let [p (:projection n)]
    {:rules (str (or (:rules p) (str "notation-contract §4-§6 con la notación " (:id n))))
     :conserves (or (:conserves p) :part)
     :check :measured
     :lost {:skipped-links (count skipped) :nodes-without-glyph 0}}))

(defn resolve-view
  "Draws `vd` (the output of `kimun.lib.views.views/view-data`) with notation
   `n` (as `notation` returns it). Returns the JSON of the contract's §11:
   `{:spec :title :diagram_type :notation :palette :level :layout :nodes
   :links :fragments :skipped :legend :projection}` (`projection`), plus
   `:looked` exactly as `vd` carries it (what the view looked at, principle
   8) when it does.

   Each node is flattened for `where` and templates as `{:id :title :label
   :kind :type :types :contains :root}` under its own keys: `:title` is its
   label, `:type` its first bound type (or \"\"), `:contains` the ids of the
   view entries whose `:parent` it is and `:root` true on the focus. In
   `hierarchy` the groups of the view are nodes too (kind `group`). When the
   notation nests (`nests-parents?`), every `:parent` that is in the view is
   a containment link (order 0); the edges follow by `:order` 1..n. An edge
   whose relation has no link goes to `:skipped` as `{:relation :source
   :target}`. Raises `:notation/no-glyph` when a node matches no glyph."
  [vd n]
  (let [pal (when-let [p (:palette n)] (or (palette (str p)) (err/raise :notation/invalid (str "unknown palette " (pr-str p)) {:palette p})))
        spec (:spec vd)
        focus (when-let [f (:focus spec)] (ref-of (str f)))
        groups (when (= "hierarchy" (:id n))
                 (map (fn [g] {:id (:id g) :kind "group" :label (:label g) :types [] :parent (:parent g) :origin :own})
                      (:groups vd)))
        entries (vec (concat groups (:nodes vd)))
        in-view (set (map :id entries))
        children (reduce (fn [acc e] (if (contains? in-view (:parent e)) (update acc (:parent e) (fnil conj []) (:id e)) acc))
                         {} entries)
        nodes (mapv (fn [e]
                      (let [flat (merge {:id (:id e) :title (:label e) :label (:label e) :kind (:kind e)
                                         :type (or (first (:types e)) "") :types (vec (:types e))
                                         :contains (get children (:id e) [])}
                                        (when (= focus (:id e)) {:root true})
                                        e)]
                        (node-view n pal e flat)))
                    entries)
        contains-link (when (nests-parents? n) (link-for n "contains"))
        nests (if contains-link
                (vec (for [e entries :when (contains? in-view (:parent e))]
                       (link-view n pal contains-link (:parent e) (:id e) nil 0)))
                [])
        drawn (map-indexed (fn [i e] [e (link-for n (str (:relation e))) (inc i)]) (:edges vd))
        lines (vec (for [[e l i] drawn :when l] (link-view n pal l (:source e) (:target e) e i)))
        links (into nests (sort-by :order (filter #(zero? (:order %)) lines)))
        links (into links (remove #(zero? (:order %)) lines))
        skipped (vec (for [[e l _] drawn :when (nil? l)]
                       {:relation (str (:relation e)) :source (:source e) :target (:target e)}))
        layout (cond-> (or (:layout n) {:kind "graph"})
                 (and focus (= "tree" (str (:kind (:layout n)))) (contains? in-view focus)) (assoc :root focus))]
    (cond-> {:spec (or (:view vd) spec)
             :title (str (or (:view vd) ""))
             :diagram_type (str (:diagram_type n ""))
             :notation (:id n)
             :palette (str (or (:palette n) ""))
             :level (str (:level n "types"))
             :layout layout
             :nodes nodes
             :links links
             :fragments (fragments links)
             :skipped skipped
             :legend (legend n pal nodes)
             :projection (projection n skipped)}
      (contains? vd :looked) (assoc :looked (:looked vd)))))
