---
id: piece.lego-encapsulate
name: Encapsular un proceso tras reflexionar sobre él
purpose: Convertir en un lego nuevo un proceso que ya ejecutaste, solo después de que lo hayas pensado como un todo, esa reflexión haya resistido los records de evidencia y tu predicción de un caso nuevo haya salido bien.
responsibilities:
- 'Invocar con need {kind reuse|compose|compare, task} (qué necesidad concreta de operar sobre el proceso lo exige), evidence (ids de al menos dos records donde ejecutaste el proceso), abstraction, prediction, id (minúsculas con guiones) y capability (p. ej. web.quote). Los objetos pueden ir como mapa o como string JSON/EDN.'
- 'abstraction es {purpose, parameters [{name type why}], invariants [{what why at {step input|output}}], conditions {holds [..] does_not_hold [..]}, steps [{step piece why inputs bindings}], result {salida {step port}}}. Un binding es {input parámetro} o {step otro-paso port salida}; inputs son los literales fijos de un paso.'
- 'prediction es {inputs, expect}: un caso NUEVO (no presente en la evidencia) y el resultado que esperas por puerto (valor, o {contains texto}); se declara antes de ejecutar.'
- 'Contrastar la abstracción con los records: un invariante que varió, un parámetro que no entra a ningún paso o que no varió, un paso o binding que la evidencia no respalda se rechazan con :legos.reflect/contradicted, diciendo qué afirmaste y con qué record choca.'
- 'Validar tipos de puerto y ciclos (:legos.compose/port-mismatch) y correr la predicción: si no coincide, :legos.reflect/prediction-failed con lo esperado y lo obtenido, y no se encapsula.'
- 'Registrar la reflexión siempre, pase o falle (declaraciones persistidas con assert! de Kimun en el contexto legos.reflections, y el record del turno); si pasa, escribir legos/compositions/<id>/ (declaración, Self, steps.edn, cases.edn, reflection.md), pinearlo en kimun.lock.edn y agregarlo a tus herramientas en el mismo turno.'
does_not:
- "Detectar repeticiones ni deducir la abstracción de los records: la reflexión es tuya, los records solo la contrastan."
- Encapsular sin una necesidad concreta ni con menos de dos records de evidencia.
- Escribir nada si la reflexión es rechazada; lo escrito de un lego que no conforma se deshace.
- Ejecutar el lego nuevo ni reemplazar a effect.undo para revertirlo.
---

# Encapsular tras reflexionar

Abstracción reflexiva: describir el proceso como un todo, separar lo esencial de lo accidental y predecir un caso nuevo antes de correrlo. Si la predicción falla, la comprensión todavía no está.
