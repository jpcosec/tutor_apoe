/**
 * El tema Astryx del tutor: la wiki de papel (`styles/paper-tokens.css`) vestida con Astryx.
 *
 * Extiende el tema `neutral` de Astryx y le pone encima los valores del papel, modo a modo:
 * superficie cálida (#FAF9F6 / #F4F3EF), tinta (#1A1A1A / #2C2C2A sobre claro), filetes de 1px
 * (#E6E4DD / #D4D2CC), radios de 2px, Inter para el cuerpo y Newsreader para los títulos.
 * Es monocromo a propósito: el acento es la propia tinta, sin colores de semáforo.
 *
 * Los mismos valores viven en `web/theme.css` (las páginas estáticas y el shell), para que todo
 * el tutor se vea un solo sistema: si cambia un color del papel, cambia en los dos sitios.
 *
 * Contraste (texto sobre el fondo del mismo modo): tinta 16,5:1, cuerpo 13,3:1, secundario
 * #73726E 4,6:1 en claro y #B8B6AD 8,5:1 en oscuro; el terciario #75736C llega a 4,5:1.
 */
import { defineTheme } from "@astryxdesign/core/theme";
import { neutralTheme } from "@astryxdesign/theme-neutral/built";

/** Un par [claro, oscuro] para un token: Astryx lo emite como `light-dark()` en CSS. */
const par = (claro: string, oscuro: string): [string, string] => [claro, oscuro];

export const TEMA_PAPEL = defineTheme({
  name: "tutor-papel",
  extends: neutralTheme,
  typography: {
    body: {
      family: "Inter",
      fallbacks: '-apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif',
    },
    heading: {
      family: "Newsreader",
      fallbacks: "Georgia, Cambria, serif",
    },
    code: {
      family: "JetBrains Mono",
      fallbacks: "ui-monospace, SFMono-Regular, Menlo, monospace",
    },
  },
  tokens: {
    // Fondos del papel (claro: los de la wiki actual; oscuro: la misma tinta cálida invertida).
    "--color-background-body": par("#FAF9F6", "#1C1B18"),
    "--color-background-surface": par("#F4F3EF", "#25241F"),
    "--color-background-card": par("#FFFFFF", "#2A2925"),
    "--color-background-muted": par("#EFECE6", "#33322D"),
    "--color-background-inverted": par("#1A1A1A", "#F4F3EF"),
    // Textos.
    "--color-text-primary": par("#1A1A1A", "#F4F3EF"),
    "--color-text-secondary": par("#73726E", "#B8B6AD"),
    "--color-text-disabled": par("#75736C", "#9A988F"),
    "--color-icon-primary": par("#1A1A1A", "#F4F3EF"),
    "--color-icon-secondary": par("#73726E", "#B8B6AD"),
    // Filetes.
    "--color-border": par("#D4D2CC", "#45433C"),
    "--color-border-emphasized": par("#B9B7B0", "#605E56"),
    "--color-border-control": par("#D4D2CC", "#45433C"),
    // El acento es la tinta: botón primario negro sobre papel, blanco sobre oscuro.
    "--color-accent": par("#1A1A1A", "#F4F3EF"),
    "--color-on-accent": par("#FAF9F6", "#1C1B18"),
    "--color-text-accent": par("#1A1A1A", "#F4F3EF"),
    "--color-icon-accent": par("#1A1A1A", "#F4F3EF"),
    "--focus-outline-color": par("#1A1A1A", "#F4F3EF"),
    // Neutro y velo, en la misma familia cálida.
    "--color-neutral": par("#EFECE6", "#33322D"),
    "--color-overlay": par("rgba(26, 26, 26, 0.32)", "rgba(0, 0, 0, 0.55)"),
    // Radios estrictos del papel (0–2px); solo el círculo completo se conserva.
    "--radius-none": "0px",
    "--radius-inner": "2px",
    "--radius-element": "2px",
    "--radius-container": "2px",
    "--radius-page": "2px",
    "--radius-chat": "2px",
    "--radius-full": "999px",
  },
});

/** El modo que pide la persona: `auto` sigue al sistema; claro y oscuro lo fuerzan. */
export type ModoTema = "system" | "light" | "dark";

export function modoDeTema(tema: string): ModoTema {
  return tema === "light" || tema === "dark" ? tema : "system";
}
