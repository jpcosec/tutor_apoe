(ns kimun.pkg.interface.contracts
  "Public interface of the `pkg` component sub-namespace `contracts`: delegating wrappers over `kimun.pkg.contracts` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.pkg.contracts :as impl]))

(def DerivedEngine "Delegates to `kimun.pkg.contracts/DerivedEngine`; see the component interface." impl/DerivedEngine)

(defn verify "Delegates to `kimun.pkg.contracts/verify`; see the component interface." [& args] (apply impl/verify args))

(defn verify-ring2-engine "Delegates to `kimun.pkg.contracts/verify-ring2-engine`; see the component interface." [& args] (apply impl/verify-ring2-engine args))

(defn make-datalog-engine "Delegates to `kimun.pkg.contracts/make-datalog-engine`; see the component interface. Used by scaffold-generated code." [& args] (apply impl/make-datalog-engine args))

(defn ring3-envelope "Delegates to `kimun.pkg.contracts/ring3-envelope`; see the component interface. Used by scaffold-generated code." [& args] (apply impl/ring3-envelope args))

(defn verify-ring1-package "Delegates to `kimun.pkg.contracts/verify-ring1-package`; see the component interface. Used by scaffold-generated code." [& args] (apply impl/verify-ring1-package args))

(defn verify-ring3-projection "Delegates to `kimun.pkg.contracts/verify-ring3-projection`; see the component interface. Used by scaffold-generated code." [& args] (apply impl/verify-ring3-projection args))

(defn verify-ring4-face "Delegates to `kimun.pkg.contracts/verify-ring4-face`; see the component interface. Used by scaffold-generated code." [& args] (apply impl/verify-ring4-face args))

(defn sync! "Delegates to `kimun.pkg.contracts/sync!` (DerivedEngine protocol method); see the component interface. Used by the multiprocess session fixture." [& args] (apply impl/sync! args))
