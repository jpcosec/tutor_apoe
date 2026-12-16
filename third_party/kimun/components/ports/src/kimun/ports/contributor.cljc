(ns kimun.ports.contributor
  "Port through which a model (a System One such as Jev, Clef or Clairic, or an
   LLM) is asked for contributions (docs/v2/drafts/decisiones-pendientes.md,
   «Respuestas con los principios del dueño», 9). The kernel never talks to a
   model: an adapter implements `Contributor`, and what it answers enters only
   as contributions through the policy (`kimun.ops.sdk` `contribute!`). This
   namespace holds no client of any kind; the only adapter today is the fixed
   one of `kimun.ops.contrib`, for tests and demos."
  (:require [clojure.string :as str]
            [kimun.base.interface.err :as err]))

(defprotocol Contributor
  "Asks a model for contributions."
  (contribute [this request]
    "Answers the `request` (`check-request`) with a sequence of contributions
     `{:r :a :b :by \"<model> <version>\" :why s :probability p}`, unchecked."))

(def tasks
  "What a model can be asked: to choose among options, to say yes or no, or to
   score."
  #{:choice :noul :score})

(defn check-request
  "Returns `request` when it is `{:task :choice|:noul|:score :question s
   :options [...] :state {...}}` (`:options` and `:state` optional), else raises
   `:action/bad-request`."
  [request]
  (let [bad (fn [msg] (err/raise :action/bad-request (str "bad contributor request: " msg)
                                 {:request (pr-str request)}))]
    (when-not (map? request) (bad (str "a request is a map, got " (pr-str request))))
    (when-let [extra (seq (remove #{:task :question :options :state} (keys request)))]
      (bad (str "unknown keys " (pr-str (vec (sort extra))))))
    (when-not (contains? tasks (:task request))
      (bad (str ":task must be one of " (pr-str (sort tasks)) ", got " (pr-str (:task request)))))
    (when-not (and (string? (:question request)) (not (str/blank? (:question request))))
      (bad (str ":question must be a non-blank string, got " (pr-str (:question request)))))
    (when-not (or (nil? (:options request)) (vector? (:options request)))
      (bad (str ":options must be a vector, got " (pr-str (:options request)))))
    (when-not (or (nil? (:state request)) (map? (:state request)))
      (bad (str ":state must be a map, got " (pr-str (:state request)))))
    request))
