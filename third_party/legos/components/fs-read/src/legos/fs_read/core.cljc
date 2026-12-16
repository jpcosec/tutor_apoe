(ns legos.fs-read.core
  "El lego `fs.read` {path, offset?=1, limit?=2000}: lineas numeradas `N: texto`
   de un archivo (dentro del proyecto, via Kimun), su `hash` (el que `fs.edit` y
   `fs.write` comprueban), `lines [primera ultima]` y `total`. Un archivo
   inexistente sugiere nombres parecidos; un directorio se lista."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [legos.kit.interface :as kit]
            [legos.world.interface :as world]))

(defn- list-dir-entries [abs]
  (->> (fs/list-dir abs) (map #(str (fs/file-name %) (when (fs/directory? %) "/"))) sort vec))

(defn- lev [^String a ^String b]
  (let [n (count b)]
    (peek (reduce (fn [prev ca]
                    (reduce (fn [row j]
                              (conj row (min (inc (peek row)) (inc (nth prev (inc j)))
                                             (+ (nth prev j) (if (= ca (nth b j)) 0 1)))))
                            [(inc (first prev))] (range n)))
                  (vec (range (inc n))) a))))

(defn- similar-names
  "Up to 3 names in the directory of `abs` that resemble its file name."
  [abs]
  (let [dir (fs/parent abs) name (str/lower-case (str (fs/file-name abs)))]
    (when (and dir (fs/directory? dir))
      (->> (fs/list-dir dir)
           (map #(str (fs/file-name %)))
           (map (fn [n] [n (let [ln (str/lower-case n)]
                             (if (or (str/includes? ln name) (str/includes? name ln)) 0 (lev ln name)))]))
           (filter (fn [[n d]] (<= d (max 3 (quot (count name) 3)))))
           (sort-by second) (map first) (take 3) vec))))

(defn execute
  "Reads a file: numbered lines `N: text`, its `hash` and the page `lines`/`total`."
  [ctx inputs]
  (let [path (kit/getk inputs "path")
        _ (when (str/blank? (str path)) (kit/fail! :legos.fs/bad-path "fs.read needs a path" {}))
        env (assoc ctx :piece-id "piece.fs-read")
        rp (world/resolve-path env path)
        abs (:abs rp)]
    (cond
      (fs/directory? abs)
      {"content" (str/join "\n" (list-dir-entries abs)) "directory" true
       "lines" [1 (count (fs/list-dir abs))] "total" (count (fs/list-dir abs)) "hash" nil}

      (not (fs/regular-file? abs))
      (let [sim (similar-names abs)]
        (kit/fail! :legos.fs/not-found
               (str "no such file: " path (when (seq sim) (str ". Did you mean: " (str/join ", " sim) "?")))
               {:path path :similar sim}))

      :else
      (let [bytes (fs/read-all-bytes abs)
            _ (when (some zero? (take 8000 bytes))
                (kit/fail! :legos.fs/binary (str path " looks like a binary file; fs.read only reads text") {:path path}))
            hash (kit/sha256 bytes)
            text (if (and (:inside? rp) (kit/session? ctx))
                   (:content (world/read-file (:world ctx) (:rel rp)))
                   (String. ^bytes bytes "UTF-8"))
            all (let [ls (str/split text #"\r?\n" -1)] (if (= "" (peek ls)) (pop ls) ls))
            total (count all)
            offset (max 1 (kit/num-input inputs "offset" 1))
            limit (max 1 (kit/num-input inputs "limit" 2000))
            _ (when (and (> offset total) (pos? total))
                (kit/fail! :legos.fs/offset-out-of-range
                       (str "offset " offset " is past the end of " path " (" total " lines)") {:total total}))
            page (take limit (drop (dec offset) all))
            numbered (map-indexed (fn [i l] (str (+ offset i) ": " l)) page)
            res (kit/overflow ctx (str/join "\n" numbered)
                          {:next-fn #(str "Use offset=" (inc %) " to continue")})
            shown-last (+ (dec offset) (count page))
            trunc (or (:truncated res)
                      (when (< shown-last total)
                        {:shown [offset shown-last] :total total
                         :next (str "Use offset=" (inc shown-last) " to continue")}))]
        (when-let [h (:read-hashes ctx)] (swap! h assoc abs hash))
        (cond-> {"content" (:text res)
                 "lines" (if (:truncated res) (let [[a b] (:shown (:truncated res))] [(+ offset a -1) (+ offset b -1)])
                             [offset shown-last])
                 "total" total "hash" hash}
          trunc (assoc "truncated" trunc))))))
