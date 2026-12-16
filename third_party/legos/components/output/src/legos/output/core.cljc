(ns legos.output.core
  "Presupuesto unico de salida de las piezas que leen (idea de pi `truncate`
   y de opencode): 2000 lineas / 50 000 bytes / 500 caracteres por linea.
   Cada corte dice la llamada siguiente para seguir leyendo, y cuando el
   texto excede el presupuesto el completo queda en
   `runs/agent-dev/out/<id>.txt` y el modelo recibe la ruta.

   Excepcion deliberada a 'toda escritura pasa por effects': estos archivos
   son la salida de una lectura (derivada, descartable), no un efecto sobre
   el mundo; viven bajo `runs/` como los records y el cache web."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]))

(def budget
  "The single output budget of every reading piece."
  {:max-lines 2000 :max-bytes 50000 :max-line-chars 500})

(defn- utf8-len [^String s] (alength (.getBytes s "UTF-8")))

(defn truncate-line
  "Cuts `s` to `max-chars` (default 500), marking how much was dropped."
  ([s] (truncate-line s (:max-line-chars budget)))
  ([s max-chars]
   (let [s (str s)]
     (if (<= (count s) max-chars)
       s
       (str (subs s 0 max-chars) " … [+" (- (count s) max-chars) " chars]")))))

(defn truncate-head
  "Keeps the head of `text` within the budget (`opts` overrides
   `:max-lines`/`:max-bytes`/`:max-line-chars`). Lines are cut first; whole
   lines are then kept while both limits hold. Returns
   `{:text :truncated? :shown [first last] :total-lines :total-bytes}`
   with 1-based inclusive `:shown` (`[0 0]` for empty text)."
  ([text] (truncate-head text nil))
  ([text opts]
   (let [{:keys [max-lines max-bytes max-line-chars]} (merge budget opts)
         text (str text)
         lines (if (str/blank? text) [] (str/split text #"\r?\n" -1))
         lines (if (and (seq lines) (= "" (peek lines))) (pop lines) lines)
         total (count lines)
         cut (mapv #(truncate-line % max-line-chars) lines)
         kept (loop [acc [] bytes 0 [l & more :as ls] cut]
                (if (or (empty? ls) (>= (count acc) max-lines))
                  acc
                  (let [b (+ bytes (utf8-len l) 1)]
                    (if (> b max-bytes) acc (recur (conj acc l) b more)))))
         n (count kept)]
     {:text (str/join "\n" kept)
      :truncated? (or (< n total) (not= cut lines))
      :lines-cut? (not= cut lines)
      :shown (if (zero? n) [0 0] [1 n])
      :total-lines total
      :total-bytes (utf8-len text)})))

(defn overflow!
  "Applies the budget to `text`. Within it: `{:text text}`. Beyond it: the
   full text is saved at `<dir>/<id>.txt` (`:dir` default
   `runs/agent-dev/out`, `:id` required) and the result is
   `{:text <head> :truncated {:shown [a b] :total n :total-bytes b
   :next <suggested call or nil> :full-path p}}`. `:next-fn` receives the
   last shown line and returns the suggested call (e.g. `Use offset=N...`);
   `:offset` shifts `:shown`/`:total` when `text` is already a page of a
   bigger source."
  [text {:keys [dir id next-fn offset budget-opts] :or {dir "runs/agent-dev/out" offset 0}}]
  (let [{:keys [shown total-lines total-bytes truncated? lines-cut?] :as h} (truncate-head text budget-opts)]
    (if-not truncated?
      {:text (:text h)}
      (let [path (when id
                   (let [p (str (fs/path dir (str id ".txt")))]
                     (fs/create-dirs dir)
                     (spit p (str text))
                     p))
            [a b] shown]
        {:text (:text h)
         :truncated (cond-> {:shown [(+ offset a) (+ offset b)]
                             :total (+ offset total-lines)
                             :total-bytes total-bytes
                             :next (when next-fn (next-fn (+ offset b)))
                             :full-path path}
                      lines-cut? (assoc :lines-cut true))}))))
