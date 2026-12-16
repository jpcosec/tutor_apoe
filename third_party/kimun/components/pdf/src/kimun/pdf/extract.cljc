(ns kimun.pdf.extract
  "PDF extraction as a derived projection, never as a re-parse: the extractor
   pod (`adapters/pdf/kimun_pdf_extract.py`, PyMuPDF when present, poppler's
   `pdftotext -bbox` otherwise) returns the page's text blocks with page number
   and bounding box, and this namespace only runs it and reads its JSON. The
   PDF stays the authority outside kimun; `blocks` is regenerable at any time
   from the same file, identified by its SHA-256. Tree-sitter never sees a PDF:
   it parses the Markdown `projection-md` writes, downstream.

   The extractor is located by `$KIMUN_PDF_EXTRACTOR` (a path to the script)
   or, in a kimun checkout, at `adapters/pdf/kimun_pdf_extract.py` — found
   from the working directory or from this namespace's own source path —
   the same posture as the tree-sitter pod lookup before `kimun pod install`
   existed."
  (:require [babashka.process :as process]
            [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.string :as str])
  #?(:clj (:import [java.io File]
                   [java.security MessageDigest]))) 

(defn- fail!
  "Raises an ex-info with `:type` and `data`."
  [type message data]
  (throw (ex-info message (assoc data :type type))))

#?(:clj
   (defn- script-at
     "The extractor script under `root` when it exists, else nil."
     [root]
     (let [f (io/file root "adapters" "pdf" "kimun_pdf_extract.py")]
       (when (.exists f) (str f)))))

#?(:clj
   (defn extractor-path
     "The extractor script this process would run: `$KIMUN_PDF_EXTRACTOR` when
      set, else `adapters/pdf/kimun_pdf_extract.py` under the working
      directory, else under the checkout this namespace was loaded from
      (its source path on the classpath); nil when none resolves."
     []
     (or (not-empty (System/getenv "KIMUN_PDF_EXTRACTOR"))
         (script-at (System/getProperty "user.dir"))
         (when-let [url (io/resource "kimun/pdf/extract.cljc")]
           (let [p (.getPath (java.net.URI. (str url)))
                 suffix "/components/pdf/src/kimun/pdf/extract.cljc"]
             (when (str/ends-with? p suffix)
               (script-at (subs p 0 (- (count p) (count suffix))))))))))

#?(:cljs
   (defn extractor-path
     "No subprocesses in CLJS: there is no extractor to locate."
     []
     nil))

(defn available?
  "True when the extractor pod resolves (`extractor-path`)."
  []
  (some? (extractor-path)))

#?(:clj
   (defn- sha256-hex
     "The SHA-256 hex of the file at `path`: the identity of the extracted-from
      PDF a projection is derived from."
     [path]
     (let [digest (MessageDigest/getInstance "SHA-256")]
       (with-open [in (io/input-stream path)]
         (let [buf (byte-array 65536)]
           (loop []
             (let [n (.read in buf)]
               (when (pos? n)
                 (.update digest buf 0 n)
                 (recur))))))
       (apply str (map #(format "%02x" %) (.digest digest))))))

#?(:clj
   (defn- python-for
     "The interpreter for `script`: `$KIMUN_PDF_PYTHON`, else the semantic
      adapter's venv python beside the script (`adapters/semantic/.venv`,
      which carries PyMuPDF since 2026-12-15), else `python3` on PATH."
     [script]
     (or (not-empty (System/getenv "KIMUN_PDF_PYTHON"))
         (let [adapters-dir (-> script io/file .getParentFile .getParentFile)
               venv-python (io/file adapters-dir "semantic" ".venv" "bin" "python")]
           (when (.exists venv-python) (str venv-python)))
         "python3")))

#?(:clj
   (defn- run-extractor
     "Runs `python3 <script> <path>`; returns the parsed JSON map. Raises
      `:pdf/extractor-missing`, `:pdf/extract-failed` (with stderr) or
      `:pdf/extract-timeout` as ex-info."
     [script path]
     (let [proc (process/process {:out :string :err :string}
                                 (python-for script) script (str path))
           res (deref proc 120000 ::timeout)]
       (when (= ::timeout res)
         (try (process/destroy-tree proc) (catch Throwable _ nil))
         (fail! :pdf/extract-timeout
                (str "the PDF extractor timed out after 120s on " path)
                {:path (str path)}))
       (let [{:keys [out exit]} res]
         (when (not= 0 exit)
           (fail! :pdf/extract-failed
                  (str "the PDF extractor failed (exit " exit ") on " path)
                  {:path (str path) :exit exit :stderr (str/trim (or (:err res) ""))}))
         (json/parse-string out true)))))

(defn blocks
  "Extracts the text blocks of the PDF at `path`:
   `{:pdf <path> :sha256 <hex> :pages <n> :blocks [{:page 1-based :bbox [x0 y0 x1 y1]
   :kind :paragraph|:heading :text}]}`. Raises `:pdf/not-found`,
   `:pdf/extractor-missing` or `:pdf/extract-failed` as ex-info."
  [path]
  #?(:clj
     (let [f (io/file path)]
       (when-not (.isFile f)
         (fail! :pdf/not-found (str "no such PDF file: " path) {:path (str path)}))
       (when-not (available?)
         (fail! :pdf/extractor-missing
                "no PDF extractor found: set KIMUN_PDF_EXTRACTOR to adapters/pdf/kimun_pdf_extract.py, run from a kimun checkout, or install PyMuPDF/poppler"
                {:path (str path)}))
       (let [parsed (run-extractor (extractor-path) path)]
         {:pdf (str path)
          :backend (keyword (or (:backend parsed) "unknown"))
          :sha256 (sha256-hex path)
          :pages (long (or (:pages parsed) 0))
          :blocks (mapv (fn [b]
                          {:page (long (:page b))
                           :bbox (mapv double (:bbox b))
                           :kind (keyword (or (:kind b) "paragraph"))
                           :text (str (:text b))})
                        (:blocks parsed))}))

     :cljs
     (fail! :pdf/extractor-missing "PDF extraction needs a subprocess (JVM/Babashka only)"
            {:path (str path)})))

(defn projection-md
  "The blocks of an extraction (`blocks`) as a Markdown projection: a header
   comment naming the source hash it derives from, then one `# Page N` section
   per page with its blocks (`##` for `:heading` blocks). Regenerable: never
   hand-edit; re-extract (`kimun pdf ingest`)."
  [{:keys [sha256 pages blocks]}]
  (let [by-page (group-by :page blocks)
        section (fn [page]
                  (str "# Page " page "\n\n"
                       (str/join "\n\n"
                                 (for [b (get by-page page)]
                                   (if (= :heading (:kind b))
                                     (str "## " (:text b))
                                     (:text b))))
                       "\n"))]
    (str "<!-- kimun:pdf-projection source-sha256:" sha256 " pages:" pages
         " (regenerate with `kimun pdf ingest`; edit the PDF, not this file) -->\n\n"
         (str/join "\n" (map section (sort (keys by-page)))))))
