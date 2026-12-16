/**
 * El índice de la wiki (panel izquierdo de la lente Lectura), con la navegación de la
 * plantilla `settings-sidebar` de Astryx (`SideNav`): primero la configuración del tutor,
 * que se edita aquí; después el resto de la base, que se genera y solo se lee, plegado por
 * carpeta (son cientos de páginas, así que cada grupo sigue siendo un `<details>`).
 * Los grupos y rótulos los arma `core/wiki-index`.
 */
import React from "react";
import { Badge } from "@astryxdesign/core/Badge";
import { SideNav, SideNavItem, SideNavSection } from "@astryxdesign/core/SideNav";
import type { WikiGroup } from "../core/wiki-index";

const Pages: React.FC<{ group: WikiGroup; activeDoc: string | null; onSelectDoc: (id: string) => void }> = ({
  group,
  activeDoc,
  onSelectDoc,
}) => (
  <>
    {group.pages.map((page) => {
      const active = page.id === activeDoc;
      return (
        <SideNavItem
          key={page.id}
          label={page.label}
          data-testid={`wiki-page-${page.id}`}
          isSelected={active}
          aria-current={active ? "page" : undefined}
          onClick={() => onSelectDoc(page.id)}
        />
      );
    })}
  </>
);

export const WikiIndex: React.FC<{
  groups: WikiGroup[];
  activeDoc: string | null;
  onSelectDoc: (id: string) => void;
}> = ({ groups, activeDoc, onSelectDoc }) => {
  const editable = groups.filter((g) => g.editable);
  const generated = groups.filter((g) => !g.editable);
  return (
    <nav className="wb-wiki-index" aria-label="Páginas de la wiki" data-testid="wiki-index">
      <SideNav>
        {editable.map((group) => (
          <div key={group.key} data-testid={`wiki-group-${group.key}`}>
            <SideNavSection title={group.label}>
              <Pages group={group} activeDoc={activeDoc} onSelectDoc={onSelectDoc} />
            </SideNavSection>
          </div>
        ))}
        {generated.length > 0 && (
          <div data-testid="wiki-generated">
            <SideNavSection title="La base · solo lectura">
              <p className="wb-wiki-index__nota">
                Se genera desde los átomos fuente. Aquí se puede leer, no cambiar.
              </p>
              {generated.map((group) => (
                <details
                  key={group.key}
                  className="wb-wiki-index__fold"
                  data-testid={`wiki-group-${group.key}`}
                  open={group.pages.some((p) => p.id === activeDoc) || undefined}
                >
                  <summary>
                    {group.label}{" "}
                    <span className="wb-wiki-index__count">
                      <Badge variant="neutral" label={String(group.pages.length)} />
                    </span>
                  </summary>
                  <Pages group={group} activeDoc={activeDoc} onSelectDoc={onSelectDoc} />
                </details>
              ))}
            </SideNavSection>
          </div>
        )}
      </SideNav>
    </nav>
  );
};
