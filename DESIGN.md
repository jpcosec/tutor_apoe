---
version: alpha
name: Tutor APOE — papel
description: Sistema visual único del tutor (shell, Conversación, wiki y módulos), monocromo sobre papel cálido, en claro y oscuro.
colors:
  ui-bg: "#FAF9F6"
  ui-paper: "#FFFFFF"
  ui-ink: "#1A1A1A"
  ui-ink-body: "#2C2C2A"
  ui-muted: "#73726E"
  ui-tertiary: "#75736C"
  ui-accent: "#1A1A1A"
  ui-on-deep: "#F4F3EF"
  ui-soft: "#EFECE6"
  ui-line: "#E6E4DD"
  ui-border2: "#D4D2CC"
  ui-focus: "#1A1A1A"
typography:
  ui-font:
    fontFamily: Inter
  ui-serif:
    fontFamily: Newsreader
    fontWeight: 500
    letterSpacing: -0.02em
  ui-mono:
    fontFamily: JetBrains Mono
rounded:
  none: 0px
  inner: 2px
  element: 2px
  container: 2px
  page: 2px
  chat: 2px
  full: 999px
---

## Overview

El tutor es una sola interfaz (`tutor web`) con varias pestañas: Conversación, Paquetes, Grafo,
la wiki de configuración y los módulos de consulta. Todas comparten el sistema de la wiki de
papel: superficie cálida, tinta casi negra y filetes finos. Es monocromo a propósito: el acento
es la propia tinta, sin colores de semáforo. La wiki lo aplica con el tema Astryx `tutor-papel`
y las páginas estáticas con las variables `--ui-*` de `web/theme.css`: un color cambia en los
dos sitios a la vez.

## Colors

- Los botones primarios, los enlaces y el foco usan `ui-accent`, que es la tinta. No hay un
  color de marca aparte.
- El texto de cuerpo va en `ui-ink-body` y los títulos en `ui-ink`. El texto secundario usa
  `ui-muted`, y `ui-tertiary` es el gris más claro permitido para texto, porque es el último
  que todavía cumple el contraste AA.
- Las separaciones son filetes de 1 px (`ui-line`; `ui-border2` en controles), no sombras ni
  fondos de color.
- Las páginas estáticas toman siempre las variables `--ui-*`; los nombres históricos
  (`--green`, `--panel`…) son alias y no se usan en CSS nuevo.

## Themes

El modo sigue al sistema (`prefers-color-scheme`) salvo que se fuerce con
`:root[data-theme="light"|"dark"]`. La wiki guarda la preferencia de la persona.

| Token | Claro | Oscuro |
|---|---|---|
| ui-bg | #FAF9F6 | #1C1B18 |
| ui-paper | #FFFFFF | #2A2925 |
| ui-ink | #1A1A1A | #F4F3EF |
| ui-ink-body | #2C2C2A | #E3E1D9 |
| ui-muted | #73726E | #B8B6AD |
| ui-tertiary | #75736C | #9A988F |
| ui-accent | #1A1A1A | #F4F3EF |
| ui-on-deep | #F4F3EF | #1C1B18 |
| ui-soft | #EFECE6 | #33322D |
| ui-line | #E6E4DD | #33322D |
| ui-border2 | #D4D2CC | #45433C |
| ui-focus | #1A1A1A | #F4F3EF |

## Typography

- Cuerpo, controles y botones en `ui-font`. Los títulos `h1` y `h2` van en `ui-serif`.
- `ui-mono` es para ids, rutas y código.

## Shapes

- Todos los radios son de 2 px; `full` queda solo para el círculo completo.

## Components

- El foco visible es un contorno de 3 px en `ui-focus` con 3 px de separación, en todo elemento
  interactivo.
- Los íconos del menú son SVG en línea con `stroke: currentColor`, para que tomen el color del
  texto en los dos modos.
- Con `prefers-reduced-motion: reduce` se quitan las transiciones y animaciones.
