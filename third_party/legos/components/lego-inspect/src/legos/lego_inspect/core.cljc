(ns legos.lego-inspect.core
  "El lego `lego.inspect` {piece}: la desencapsulacion de APOS. De un lego
   compuesto devuelve sus pasos y el porque de cada uno, y la reflexion con la
   que se encapsulo; de uno de codigo, el componente que lo implementa."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [legos.kit.interface :as kit]
            [legos.lego.interface :as lego]
            [legos.world.interface :as world]))

(defn execute
  "Declaration, steps (with their why) and reflection of a composed lego, or the component of a code lego."
  [ctx inputs]
  (let [pid (str (kit/getk inputs "piece"))
        w (:world ctx)
        _ (when-not w (kit/fail! :legos.inspect/no-world "lego.inspect needs the live world" {}))
        pieces (lego/pieces-of (world/db w))
        p (get pieces pid)
        _ (when-not p
            (kit/fail! :legos.inspect/unknown-piece
                       (str "no declared piece " (pr-str pid) "; declared: " (str/join ", " (keys pieces)))
                       {:piece pid}))
        root (world/project-root w)
        decl (select-keys p [:id :capability :inputs :outputs :implements :completion-tests])
        decl (assoc decl :effects (vec (sort (:effects p))))]
    (if-let [name (:composition p)]
      (let [steps (lego/composition-steps root name)
            refl (fs/path (lego/lego-dir root p) "reflection.md")]
        {"declaration" decl
         "steps" (vec (for [st (:steps steps)] (select-keys st [:step :piece :inputs :bindings :why])))
         "result" (:result steps)
         "reflection" (when (fs/regular-file? refl) (slurp (str refl)))
         "component" nil})
      {"declaration" decl "steps" [] "reflection" nil "component" (:component p)})))
