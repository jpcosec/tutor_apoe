import { Theme } from "@astryxdesign/core/theme";
import { render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { TEMA_PAPEL } from "../app/tema-papel";
import { PackagesView, etapaDe } from "./PackagesView";

const PAQUETES = [
  { id: "a".repeat(32), title: "Fuente sin resumen" },
  { id: "b".repeat(32), title: "Fuente activa" },
];

const DETALLES: Record<string, unknown> = {
  [PAQUETES[0]!.id]: {
    ...PAQUETES[0],
    source: "capitulo.pdf",
    chunks: [{ id: "p1-c0" }],
    outline: null,
    graph: null,
    revision: 0,
    activated: null,
  },
  [PAQUETES[1]!.id]: {
    ...PAQUETES[1],
    source: "https://ejemplo.org/texto",
    chunks: [{ id: "web-c0" }, { id: "web-c1" }],
    outline: { atoms: [{ id: "s1" }] },
    graph: { nodes: [{ id: "n1" }] },
    revision: 2,
    activated: "kbs/ejemplo",
  },
};

function montar() {
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string) => ({
      ok: true,
      json: async () => (url === "/api/packages" ? PAQUETES : DETALLES[url.split("/").at(-1)!]),
    })),
  );
  return render(
    <Theme theme={TEMA_PAPEL} mode="light">
      <PackagesView />
    </Theme>,
  );
}

afterEach(() => vi.unstubAllGlobals());

describe("PackagesView (wiki)", () => {
  it("la etapa de un paquete se deriva de su detalle", () => {
    expect(etapaDe({ id: "x", title: "t" })).toBe("incorporada");
    expect(etapaDe({ id: "x", title: "t", outline: { atoms: [] } })).toBe("comprendida");
    expect(etapaDe({ id: "x", title: "t", graph: { nodes: [] } })).toBe("conectada");
    expect(etapaDe({ id: "x", title: "t", activated: "kbs/x" })).toBe("activa");
  });

  it("lista la biblioteca en tabla con la etapa de cada paquete", async () => {
    montar();
    expect(await screen.findByText("Fuente activa")).toBeTruthy();
    expect(screen.getByText("Fuente sin resumen")).toBeTruthy();
    expect(screen.getByText("Activa")).toBeTruthy();
    expect(screen.getByText("Incorporada")).toBeTruthy();
    // El asistente de paquetes (la vista anterior) sigue siendo donde se trabaja cada paquete.
    expect(screen.getAllByRole("link", { name: /asistente de paquetes/i }).length).toBeGreaterThan(0);
  });

  it("el tablero agrupa una tarjeta por paquete en su etapa", async () => {
    montar();
    await screen.findByText("Fuente activa");
    screen.getByRole("radio", { name: /tablero/i }).click();
    await waitFor(() => expect(screen.getByTestId("paquetes-tablero")).toBeTruthy());
    expect(screen.getByText("Comprendida")).toBeTruthy();
    expect(screen.getAllByText("Seguir en el asistente").length).toBe(2);
  });
});
