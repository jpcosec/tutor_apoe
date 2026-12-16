/**
 * La biblioteca de paquetes de precarga del tutor (`/api/packages`): el listado y un detalle
 * por paquete. Es la misma API que usa la página clásica de paquetes; aquí vive en `core`
 * (capa 0, sin React) para que la vista de la wiki no llame a `fetch` directamente.
 *
 * La etapa de un paquete no viene del servidor: se deriva de su detalle. Cada paso del
 * asistente de paquetes deja su pieza en el documento (`outline`, `graph`, `activated`).
 */

export interface PaqueteListado {
  id: string;
  title: string;
}

export interface PaqueteDetalle {
  [clave: string]: unknown;
  id: string;
  title: string;
  source?: string;
  chunks?: unknown[];
  outline?: { atoms?: unknown[] } | null;
  graph?: { nodes?: unknown[] } | null;
  revision?: number;
  activated?: string | null;
}

export type EtapaId = "incorporada" | "comprendida" | "conectada" | "activa";

/** La etapa de un paquete se lee de su detalle: cada paso deja su pieza en el documento. */
export function etapaDe(p: PaqueteDetalle): EtapaId {
  if (p.activated) return "activa";
  if (p.graph) return "conectada";
  if (p.outline) return "comprendida";
  return "incorporada";
}

type FetchLike = (input: string, init?: RequestInit) => Promise<Response>;

async function leerJson(fetchImpl: FetchLike, url: string): Promise<unknown> {
  const res = await fetchImpl(url);
  if (!res.ok) throw new Error(url);
  return res.json();
}

/** Lee la biblioteca completa: el listado y el detalle de cada paquete (para su etapa). */
export async function leerPaquetes(
  fetchImpl: FetchLike = (input, init) => fetch(input, init),
): Promise<PaqueteDetalle[]> {
  const listado = (await leerJson(fetchImpl, "/api/packages")) as PaqueteListado[];
  return Promise.all(
    listado.map(async (p) => {
      try {
        return (await leerJson(fetchImpl, `/api/packages/${p.id}`)) as PaqueteDetalle;
      } catch {
        return { id: p.id, title: p.title };
      }
    }),
  );
}
