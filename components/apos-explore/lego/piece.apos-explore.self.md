---
id: piece.apos-explore
name: Explorador de la base APOS
purpose: Buscar átomos de la teoría APOS por una consulta en lenguaje natural y
  devolver los hits rankeados, para que el agente lea después los que elija.
responsibilities:
- llamar a la búsqueda de Kimun (search-terms, K6) sobre el grafo vivo del mundo
- filtrar los hits a la clase apos.onto/KnowledgeAtom (solo átomos, con subclases)
- devolver id, título, score y tags de cada hit, sin leer los átomos
does_not:
- leer el contenido de los átomos (eso es knowledge.read, pieza de legos)
- escribir ni modificar conocimiento alguno
- responder la pregunta del estudiante ni componer la respuesta final
---

# Explorador de la base APOS
