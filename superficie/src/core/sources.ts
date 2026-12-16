/**
 * Fuentes anclables y documentos de átomo: qué modelos cuentan como fuente, cómo se cita el
 * origen desde un átomo y cómo se ordenan las fuentes. Puro (capa 0): lo usa el shell para
 * decidir destinos sin cargar la vista de anclaje, que trae el editor ProseMirror.
 */
import type { Edge, GraphDocument } from "./contract";

/** `FuenteDoc:acta` o `acta` → `acta`. */
export function bareId(ref: string): string {
  const i = ref.indexOf(":");
  return (i >= 0 ? ref.slice(i + 1) : ref).trim();
}

/** `endpoint` (`Model:name` o `name`) nombra al documento `id`. */
export function isEndpoint(endpoint: string, id: string): boolean {
  return endpoint === id || endpoint.endsWith(`:${id}`);
}

/**
 * Consumidores del átomo: aristas que llegan a él (InformeDoc, SpecNodeDoc… apuntan al átomo)
 * y aristas que salen de él, salvo las que vuelven a su FuenteDoc de origen.
 */
export function downstreamLinks(edges: Edge[], atomId: string, sourceId?: string | null): Edge[] {
  return edges.filter((e) => {
    if (isEndpoint(e.target, atomId)) return !isEndpoint(e.source, atomId);
    if (isEndpoint(e.source, atomId)) {
      if (sourceId && isEndpoint(e.target, bareId(sourceId))) return false;
      return !e.target.toLowerCase().startsWith("fuente");
    }
    return false;
  });
}

/** Modelos de átomo: `AtomDoc` (demo y deskops), `AtomicDocumentDoc`, `ProtoAtomDoc`… */
export function isAtomModel(modelName: string): boolean {
  return modelName.toLowerCase().includes("atom");
}

/** Modelos que el demo nombra como fuente (`FuenteDoc`, `ActaDoc`, `*SourceDoc`). */
export function isNamedSourceModel(modelName: string): boolean {
  const m = modelName.toLowerCase();
  return m.includes("fuente") || m.includes("acta") || m.includes("source");
}

/** Texto anclable de un documento: `body`, `text`, `texto`, `cuerpo` o `content` no vacíos. */
export function sourceTextOf(payload: Record<string, unknown> | undefined): string {
  const fields = payload ?? {};
  for (const key of ["body", "text", "texto", "cuerpo", "content"]) {
    const v = fields[key];
    if (typeof v === "string" && v.trim().length > 0) return v;
  }
  return "";
}

/**
 * Fuente anclable: un modelo nombrado como fuente (demo) o, en un store real sin FuenteDoc
 * (`ArchitectureNarrativeDoc`, `RequestDoc`, `PlanDoc`…), cualquier documento no-átomo con prosa.
 */
export function isAnchorableSource(doc: GraphDocument): boolean {
  if (isAtomModel(doc.model_name)) return false;
  return isNamedSourceModel(doc.model_name) || sourceTextOf(doc.payload).length > 0;
}

/** Referencia del átomo a su origen: `source` (demo), `fuente_ref` o `provenance` (AtomDoc de deskops). */
export function atomSourceRef(atom: GraphDocument): string {
  const fields = atom.payload ?? {};
  for (const key of ["source", "fuente_ref", "provenance"]) {
    const v = fields[key];
    if (typeof v === "string" && v.trim()) return v.trim();
  }
  return "";
}

const normPath = (p: string) => p.split("#")[0]!.replace(/^\.?\//, "").trim();

/**
 * Un átomo pertenece a la fuente si su referencia la nombra por id (`FuenteDoc:acta`, `acta`)
 * o por ruta (`provenance: docs/architecture/x.md`); vacía no pertenece a ninguna.
 */
export function atomBelongsToSource(atom: GraphDocument, sourceId: string, sourcePath?: string | null): boolean {
  const ref = atomSourceRef(atom);
  if (!ref) return false;
  if (bareId(ref) === bareId(sourceId)) return true;
  return Boolean(sourcePath) && normPath(ref) === normPath(sourcePath!);
}

/** Fuentes ordenadas: primero las nombradas como fuente, luego las que más átomos citan. */
export function rankSources(documents: GraphDocument[]): GraphDocument[] {
  const atoms = documents.filter((d) => isAtomModel(d.model_name));
  const cited = (d: GraphDocument) => atoms.filter((a) => atomBelongsToSource(a, d.id, d.path)).length;
  return documents
    .filter(isAnchorableSource)
    .map((d, i) => ({ d, i, named: isNamedSourceModel(d.model_name) ? 1 : 0, n: cited(d) }))
    .sort((a, b) => b.named - a.named || b.n - a.n || a.i - b.i)
    .map((x) => x.d);
}
