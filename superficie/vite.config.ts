import { defineConfig } from "vitest/config";
import react from "@vitejs/plugin-react";
import stylex from "@stylexjs/unplugin";
import { availableParallelism } from "node:os";
import { fileURLToPath } from "node:url";
import { assistantPlugin } from "./assistant/vite-plugin";

/**
 * El compilador de StyleX, solo para nuestro código (`src/`): Astryx llega ya compilado en
 * `astryx.css` y nunca pasa por aquí. Por eso se filtra por carpeta y se quita el `config` del
 * plugin, que sacaría a `@astryxdesign/*` de la optimización de dependencias. El CSS que emite
 * va sin capa al final de la hoja principal, encima de `astryx-base` y `astryx-theme`.
 */
function stylexDeLaApp() {
  const nuestro = fileURLToPath(new URL("./src/", import.meta.url));
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  const plugin = stylex.vite({
    useCSSLayers: false,
    cssInjectionTarget: (archivo: string) => /(^|\/)main[.-][^/]*\.css$/.test(archivo),
  }) as any;
  const transformar =
    typeof plugin.transform === "function" ? plugin.transform : plugin.transform.handler;
  delete plugin.config;
  plugin.transform = function (this: unknown, codigo: string, id: string, ...resto: unknown[]) {
    if (id.includes("/node_modules/") || !id.startsWith(nuestro)) return null;
    return transformar.call(this, codigo, id, ...resto);
  };
  return plugin;
}

// En desarrollo, /sldb se redirige al `sldb serve` y /desk a la vista HTTP de deskops.
const sldbTarget = process.env.SLDB_TARGET ?? "http://127.0.0.1:8085";
const deskTarget = process.env.DESK_TARGET ?? "http://127.0.0.1:8091";

export default defineConfig(({ command }) => ({
  // Compilada, la superficie es la wiki de `tutor web`: se sirve bajo /wiki/ y queda dentro del paquete
  // (src/tutor/static/wiki, versionada: quien usa el tutor no tiene Node). En `vite dev`, en la raíz.
  base: process.env.SUPERFICIE_BASE ?? (command === "build" ? "/wiki/" : "/"),
  // El asistente (solo en `vite dev`) edita el mismo store que sirve `sldb serve`.
  plugins: [stylexDeLaApp(), react(), assistantPlugin({ sldbTarget })],
  resolve: { dedupe: ["react", "react-dom", "@astryxdesign/core"] },
  build: {
    outDir: process.env.SUPERFICIE_OUT ?? "../src/tutor/static/wiki",
    emptyOutDir: true,
    rollupOptions: {
      input: { main: "index.html" },
      // Astryx y React van a chunks propios: el principal queda con el código del tutor y
      // los chunks compartidos se cachean entre visitas (sus nombres no cambian al editar una vista).
      output: {
        manualChunks(id: string) {
          if (id.includes("node_modules/@astryxdesign")) return "astryx";
          if (id.includes("node_modules/react-dom") || id.includes("node_modules/react/") || id.includes("node_modules/scheduler")) return "react";
          return undefined;
        },
      },
    },
  },
  server: {
    proxy: {
      "/sldb": { target: sldbTarget, changeOrigin: true, rewrite: (path) => path.replace(/^\/sldb/, "") },
      "/desk": { target: deskTarget, changeOrigin: true, rewrite: (path) => path.replace(/^\/desk/, "") },
    },
  },
  test: {
    environment: "jsdom",
    globals: true,
    setupFiles: ["./src/test-setup.ts"],
    // Un archivo por núcleo hacía fallar pruebas al azar por tiempos de espera: se limita
    // la concurrencia a la mitad de los núcleos, con techo de 4.
    maxWorkers: Math.min(4, Math.max(1, Math.floor(availableParallelism() / 2))),
  },
}));
