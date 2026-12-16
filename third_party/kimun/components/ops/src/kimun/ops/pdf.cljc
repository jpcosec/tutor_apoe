(ns kimun.ops.pdf
  "PDF ingestion (the ops face of `kimun.pdf.interface.extract`): `blocks`
   extracts without writing; `ingest!` writes the Markdown projection
   (`<name>.pdf.md`, next to the PDF or under `:out-dir`) through the K1
   activity funnel, so the projection is a recorded, revertible write like
   every other. The PDF itself is never modified and stays the authority;
   the projection is a derived file, regenerable by re-ingesting."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [kimun.ops.activity :as activity]
            [kimun.pdf.interface.extract :as pdf])
  #?(:clj (:import [java.io File])))

(defn blocks
  "The extraction of the PDF at `path`: `{:pdf :sha256 :pages :blocks}` (see
   `kimun.pdf.interface.extract/blocks`). Writes nothing."
  [path]
  (pdf/blocks path))

#?(:clj
   (defn- git-root
     "The nearest ancestor directory of `dir` holding `.git`, or nil."
     [dir]
     (loop [d (some-> dir io/file .getAbsoluteFile)]
       (when d
         (if (.exists (io/file d ".git"))
           (str d)
           (recur (.getParentFile d)))))))

(defn ingest!
  "Extracts `path` and writes its Markdown projection through the activity
   funnel: `:out-dir` (default: the PDF's own directory), `:root` (default:
   the git root above the PDF, else its directory). Returns the extraction
   plus `:projection` (the written path) and `:activity`."
  [path & {:keys [out-dir root]}]
  (let [res (pdf/blocks path)
        md (pdf/projection-md res)
        src (io/file path)
        dir (or out-dir (.getParent src) ".")
        base (str/replace (.getName src) #"(?i)\.pdf$" "")
        target (str (io/file dir (str base ".pdf.md")))
        root (or root #?(:clj (git-root (.getAbsolutePath src))
                         :cljs nil)
                 (.getParent (.getAbsoluteFile src))
                 ".")]
    (assoc (activity/record-write! root [{:path target :content md}]
                                   {:op :pdf-ingest
                                    :reason (str "PDF projection of " (.getName src))})
           :projection target
           :pdf (:pdf res)
           :sha256 (:sha256 res)
           :pages (:pages res)
           :blocks (:blocks res))))
