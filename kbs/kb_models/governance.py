"""El documento que gobierna el rol del tutor (adaptado de `AgentDoc` del esquema de referencia).

Tag semántico `type.governance.agent`: `kb` lo excluye de toda proyección y del índice;
lo cambian personas, no agentes: por eso es `authored` (texto escrito con intención, que se
edita en la wiki de configuración de `tutor web`) y no `generated` como el resto de la KB. Declara quién es el tutor (`framing`, de persona.md), qué
normas sigue al responder (`instructions`, de prompt_policy.md) y qué proyección de la KB ve.
"""

from __future__ import annotations

from typing import Literal

from pydantic import BaseModel, Field
from sldb.api import StructuredNLDoc

from .apos import AtomTag


class StaticSection(BaseModel):
    """Una sección fija de las instrucciones del agente: los documentos con ese tag."""

    tag: str = Field(description="Tag de modelo de la KB (ej. type.knowledge.atom).")
    title: str = Field(description="Título de la sección en las instrucciones.")
    render: Literal["documents", "cited", "framing", "step_graph"] = Field(
        default="documents", description="Cómo se renderizan los documentos de la sección."
    )


class AgentDoc(StructuredNLDoc):
    """Un agente del runtime: su encuadre, sus normas, lo que ve y cómo falla."""

    __family__ = "agent"
    __authority__ = "authored"
    __semantics__ = {"type": ["governance", "agent"], "workspace": ["knowledge"]}
    __template__ = """---
id: ⸢rev•id⸥
title: ⸢rev•title⸥
role: ⸢rev•role⸥
projection: ⸢rev•projection⸥
static: ⸢rev•static⸥
dynamic: ⸢rev•dynamic⸥
tools: ⸢rev•tools⸥
on_failure: ⸢rev•on_failure⸥
policies: ⸢rev•policies⸥
tags: ⸢rev•tags⸥
provenance: ⸢optrev•provenance⸥
summary: ⸢rev•summary⸥
---

# ⸢render•title⸥

## Framing

⸢rev•framing⸥

## Instructions

⸢rev•instructions⸥
""".strip()

    id: str = Field(description="Identificador estable, por convención 'agent-<rol>'.")
    title: str = Field(description="Nombre legible del agente.")
    role: str = Field(description="Rol con que lo nombra el runtime (ej. tutor).")
    framing: str = Field(description="Quién es este agente y qué hace (la persona).")
    instructions: str = Field(description="Normas que sigue al responder (la política de prompt).")
    projection: str = Field(default="all", description="ProjectionDoc que define su porción de la KB.")
    static: list[StaticSection] = Field(default_factory=list, description="Secciones fijas de sus instrucciones.")
    dynamic: list[str] = Field(default_factory=list, description="Campos que el turno le entrega.")
    tools: list[str] = Field(default_factory=list, description="Tools de lectura de su porción de la KB.")
    on_failure: Literal["open", "closed"] = Field(default="closed", description="Qué devuelve si el modelo falla.")
    policies: list[Literal["deny_if_no_context"]] = Field(
        default_factory=list, description="Políticas deterministas del runtime, en orden."
    )
    tags: list[AtomTag] = Field(default_factory=list, description="Tags editoriales (agent:<rol>).")
    provenance: str | None = Field(default=None, description="De dónde sale la declaración.")
    summary: str = Field(description="Una línea: qué hace este agente.")


class ProjectionDoc(StructuredNLDoc):
    """La porción de la KB visible para un rol del tutor."""

    __family__ = "knowledge"
    __semantics__ = {
        "type": ["knowledge", "projection"],
        "workspace": ["knowledge", "projections"],
    }
    __template__ = """---
name: ⸢rev•name⸥
stores: ⸢rev•stores⸥
models: ⸢rev•models⸥
relations: ⸢rev•relations⸥
actions: ⸢rev•actions⸥
aliases: ⸢rev•aliases⸥
naming: ⸢rev•naming⸥
display: ⸢rev•display⸥
key: ⸢rev•key⸥
matching: ⸢rev•matching⸥
exposed: ⸢optrev•exposed⸥
mutability: ⸢optrev•mutability⸥
---

# ⸢render•name⸥

⸢rev•description⸥
""".strip()

    name: str = Field(description="Nombre de la proyección.")
    stores: list[str] = Field(default_factory=lambda: ["local"], description="Stores visibles.")
    models: list[str] = Field(default_factory=list, description="Modelos visibles.")
    relations: list[dict[str, str]] = Field(default_factory=list, description="Relaciones visibles y su modo de acceso.")
    actions: list[str] = Field(default_factory=list, description="Acciones declaradas.")
    aliases: list[str] = Field(default_factory=list, description="Alias visibles.")
    naming: dict[str, str] = Field(default_factory=dict, description="Reglas de nombres por modelo.")
    display: dict[str, str] = Field(default_factory=dict, description="Reglas de presentación por modelo.")
    key: dict[str, str] = Field(default_factory=dict, description="Campos de identificación por modelo.")
    matching: dict[str, int | float] = Field(default_factory=dict, description="Parámetros de coincidencia.")
    exposed: bool | None = Field(default=None, description="Visibilidad desde otros stores.")
    mutability: int | None = Field(default=None, ge=0, le=3, description="Nivel de escritura permitido.")
    description: str = Field(default="", description="Propósito y límites de la proyección.")
