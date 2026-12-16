/**
 * El rechazo de SLDB al guardar, para leerlo: un título en palabras y debajo el mensaje del
 * servidor, sin traducir ni resumir (es el contrato del tipo el que habla). Se dibuja con el
 * `Banner` de Astryx; el contenedor conserva el `role="alert"` y el `data-testid` de siempre.
 */
import React from "react";
import { Banner } from "@astryxdesign/core/Banner";

export const AvisoGuardado: React.FC<{
  titulo: string;
  mensaje: string;
  testId?: string;
  onDismiss?: () => void;
}> = ({ titulo, mensaje, testId = "prosa-save-error", onDismiss }) => (
  <div role="alert" data-testid={testId}>
    <Banner
      status="error"
      title={titulo}
      description={mensaje}
      isDismissable={Boolean(onDismiss)}
      onDismiss={onDismiss}
      dismissLabel="Cerrar el aviso"
    />
  </div>
);
