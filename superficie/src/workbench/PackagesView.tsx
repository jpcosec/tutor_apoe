/**
 * Paquetes en la wiki: la biblioteca de precarga (`/api/packages`, la misma API que usa
 * `static/packages.html`) vista como tabla y como tablero por etapa.
 *
 * Es una vista de lectura: la etapa de un paquete se deriva de su detalle (¿tiene resumen?,
 * ¿tiene grafo?, ¿está activado?) y las acciones que la cambian —incorporar una fuente,
 * generar el resumen, condensar, activar, editar átomos y conversar— siguen viviendo en el
 * asistente de paquetes, porque son operaciones con modelo en el servidor. Desde aquí se
 * llega a él con «Abrir el asistente de paquetes», que el shell traduce a la pestaña Paquetes.
 *
 * Tabla y tablero siguen el patrón de las plantillas `table-page` y `kanban-board` de Astryx:
 * cabecera con título y acción, fila de alcance y búsqueda, tabla a ras; y una columna por
 * etapa con una tarjeta por paquete. Las columnas del tablero se desplazan en horizontal en
 * pantallas angostas en vez de desbordar la página.
 */
import React, { useEffect, useMemo, useState } from "react";
import * as stylex from "@stylexjs/stylex";
import {
  Badge,
  Banner,
  Button,
  Card,
  EmptyState,
  Heading,
  Layout,
  LayoutContent,
  LayoutHeader,
  SegmentedControl,
  SegmentedControlItem,
  Table,
  Text,
  TextInput,
  VStack,
  HStack,
  StackItem,
} from "@astryxdesign/core";
import type { TableColumn } from "@astryxdesign/core/Table";

interface PaqueteListado {
  id: string;
  title: string;
}

interface PaqueteDetalle {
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

type EtapaId = "incorporada" | "comprendida" | "conectada" | "activa";

const ETAPAS: { id: EtapaId; titulo: string; ayuda: string; variante: "neutral" | "success" }[] = [
  { id: "incorporada", titulo: "Incorporada", ayuda: "La fuente está, falta el resumen.", variante: "neutral" },
  { id: "comprendida", titulo: "Comprendida", ayuda: "Ya hay átomos; falta el grafo.", variante: "neutral" },
  { id: "conectada", titulo: "Conectada", ayuda: "El grafo está listo para activar.", variante: "neutral" },
  { id: "activa", titulo: "Activa", ayuda: "El tutor ya conversa con esta base.", variante: "success" },
];

/** La etapa de un paquete se lee de su detalle: cada paso deja su pieza en el documento. */
export function etapaDe(p: PaqueteDetalle): EtapaId {
  if (p.activated) return "activa";
  if (p.graph) return "conectada";
  if (p.outline) return "comprendida";
  return "incorporada";
}

const tituloEtapa = (id: EtapaId) => ETAPAS.find((e) => e.id === id)?.titulo ?? id;
const varianteEtapa = (id: EtapaId) =>
  ETAPAS.find((e) => e.id === id)?.variante ?? ("neutral" as const);

async function leerJson(url: string): Promise<unknown> {
  const res = await fetch(url);
  if (!res.ok) throw new Error(url);
  return res.json();
}

/** Lee la biblioteca completa: el listado y el detalle de cada paquete (para su etapa). */
export async function leerPaquetes(): Promise<PaqueteDetalle[]> {
  const listado = (await leerJson("/api/packages")) as PaqueteListado[];
  return Promise.all(
    listado.map(async (p) => {
      try {
        return (await leerJson(`/api/packages/${p.id}`)) as PaqueteDetalle;
      } catch {
        return { id: p.id, title: p.title };
      }
    }),
  );
}

const styles = stylex.create({
  tablero: {
    display: "flex",
    gap: "16px",
    overflowX: "auto",
    paddingBottom: "8px",
    alignItems: "flex-start",
  },
  columna: {
    flexGrow: 1,
    flexShrink: 0,
    flexBasis: "260px",
    minWidth: "min(260px, 100%)",
    maxWidth: "320px",
  },
  tablaScrolleable: {
    overflowX: "auto",
  },
  tarjetaMeta: {
    overflowWrap: "anywhere",
  },
});

type Fila = PaqueteDetalle & { etapa: EtapaId };

const COLUMNAS: TableColumn<Fila>[] = [
  {
    key: "title",
    header: "Paquete",
    renderCell: (f) => (
      <VStack gap={0}>
        <Text weight="semibold">{f.title}</Text>
        {f.source && (
          <span {...stylex.props(styles.tarjetaMeta)}>
            <Text type="supporting" color="secondary">
              {f.source}
            </Text>
          </span>
        )}
      </VStack>
    ),
  },
  {
    key: "etapa",
    header: "Etapa",
    renderCell: (f) => <Badge label={tituloEtapa(f.etapa)} variant={varianteEtapa(f.etapa)} />,
  },
  { key: "chunks", header: "Fragmentos", renderCell: (f) => String(f.chunks?.length ?? 0) },
  {
    key: "atoms",
    header: "Átomos",
    renderCell: (f) => String(f.outline?.atoms?.length ?? 0),
  },
  {
    key: "nodes",
    header: "Conceptos",
    renderCell: (f) => String(f.graph?.nodes?.length ?? 0),
  },
  { key: "revision", header: "Revisión", renderCell: (f) => String(f.revision ?? 0) },
];

export const PackagesView: React.FC = () => {
  const [paquetes, setPaquetes] = useState<Fila[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [vista, setVista] = useState("tabla");
  const [busqueda, setBusqueda] = useState("");

  useEffect(() => {
    let activo = true;
    leerPaquetes()
      .then((lista) => {
        if (activo) setPaquetes(lista.map((p) => ({ ...p, etapa: etapaDe(p) })));
      })
      .catch(() => {
        if (activo) setError("No se pudo leer la biblioteca de paquetes de este servidor.");
      });
    return () => {
      activo = false;
    };
  }, []);

  const visibles = useMemo(() => {
    const q = busqueda.trim().toLowerCase();
    return (paquetes ?? []).filter(
      (p) => !q || p.title.toLowerCase().includes(q) || (p.source ?? "").toLowerCase().includes(q),
    );
  }, [paquetes, busqueda]);

  const enEtapa = (id: EtapaId) => visibles.filter((p) => p.etapa === id);

  return (
    <Layout
      height="fill"
      contentWidth={1100}
      header={
        <LayoutHeader hasDivider padding={4} paddingBlockEnd={4}>
          <VStack gap={3}>
            <HStack gap={4} vAlign="start">
              <StackItem size="fill">
                <VStack gap={1}>
                  <Heading level={1}>Paquetes</Heading>
                  <Text type="supporting" color="secondary">
                    {paquetes
                      ? `${paquetes.length} paquete${paquetes.length === 1 ? "" : "s"} en esta biblioteca.`
                      : "Las fuentes precargadas y la etapa de cada una."}
                  </Text>
                </VStack>
              </StackItem>
              <Button
                label="Abrir el asistente de paquetes"
                variant="primary"
                href="/packages?embed=1"
              />
            </HStack>
            <HStack gap={3} vAlign="center" wrap="wrap">
              <SegmentedControl
                label="Vista de paquetes"
                value={vista}
                onChange={setVista}
                size="md"
              >
                <SegmentedControlItem value="tabla" label="Tabla" />
                <SegmentedControlItem value="tablero" label="Tablero" />
              </SegmentedControl>
              <TextInput
                label="Buscar paquetes"
                isLabelHidden
                placeholder="Buscar por título o fuente…"
                value={busqueda}
                onChange={(v) => setBusqueda(v)}
              />
            </HStack>
          </VStack>
        </LayoutHeader>
      }
      content={
        <LayoutContent>
          <VStack gap={4}>
            {error && (
              <Banner
                status="error"
                title="No se pudieron leer los paquetes"
                description={error}
              />
            )}
            {paquetes === null && !error && (
              <Text color="secondary" aria-live="polite">
                Leyendo tus paquetes…
              </Text>
            )}
            {paquetes !== null && visibles.length === 0 && (
              <EmptyState
                title={busqueda ? "Ningún paquete coincide con la búsqueda" : "Todavía no hay paquetes"}
                description={
                  busqueda
                    ? "Prueba con otro título o fuente."
                    : "Incorpora tu primera fuente en el asistente de paquetes: cada una se vuelve un árbol revisable, con sus propios átomos y grafo."
                }
                actions={
                  !busqueda ? (
                    <Button label="Crear el primer paquete" variant="primary" href="/packages?embed=1" />
                  ) : undefined
                }
              />
            )}
            {paquetes !== null && visibles.length > 0 && vista === "tabla" && (
              <div {...stylex.props(styles.tablaScrolleable)}>
                <Table<Fila> data={visibles} columns={COLUMNAS} idKey="id" />
              </div>
            )}
            {paquetes !== null && visibles.length > 0 && vista === "tablero" && (
              <div {...stylex.props(styles.tablero)} data-testid="paquetes-tablero">
                {ETAPAS.map((etapa) => (
                  <div key={etapa.id} {...stylex.props(styles.columna)}>
                    <VStack gap={3}>
                      <HStack gap={2} vAlign="center">
                        <Heading level={3}>{etapa.titulo}</Heading>
                        <Badge label={String(enEtapa(etapa.id).length)} variant="neutral" />
                      </HStack>
                      <Text type="supporting" color="secondary">
                        {etapa.ayuda}
                      </Text>
                      {enEtapa(etapa.id).map((p) => (
                        <Card key={p.id} padding={3}>
                          <VStack gap={2}>
                            <Text weight="semibold">{p.title}</Text>
                            {p.source && (
                              <span {...stylex.props(styles.tarjetaMeta)}>
                                <Text type="supporting" color="secondary">
                                  {p.source}
                                </Text>
                              </span>
                            )}
                            <Text type="supporting" color="secondary">
                              {p.chunks?.length ?? 0} fragmentos · {p.outline?.atoms?.length ?? 0}{" "}
                              átomos · {p.graph?.nodes?.length ?? 0} conceptos
                            </Text>
                            <Button
                              label="Seguir en el asistente"
                              variant="ghost"
                              size="sm"
                              href="/packages?embed=1"
                            />
                          </VStack>
                        </Card>
                      ))}
                      {enEtapa(etapa.id).length === 0 && (
                        <Text type="supporting" color="secondary">
                          Nada en esta etapa.
                        </Text>
                      )}
                    </VStack>
                  </div>
                ))}
              </div>
            )}
          </VStack>
        </LayoutContent>
      }
    />
  );
};
