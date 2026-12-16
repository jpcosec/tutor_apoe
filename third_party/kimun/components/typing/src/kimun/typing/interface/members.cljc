(ns kimun.typing.interface.members
  "Public interface of the `typing` component sub-namespace `members`: delegating wrappers over `kimun.typing.members` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.typing.members :as impl]))

(defn members-under "Delegates to `kimun.typing.members/members-under`; see the component interface." [& args] (apply impl/members-under args))
