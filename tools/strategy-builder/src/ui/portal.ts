// Floating layers rendered outside the module tree (the phone menu drawer) still need the
// module's scoped styles and theme, so they go into a container with the same root classes,
// inside the Shadow DOM when the module is isolated.

let classes = 'trsb';
let parent: ShadowRoot | HTMLElement | null = null;
let node: HTMLDivElement | null = null;

export function setPortalParent(p: ShadowRoot | HTMLElement) { parent = p; node = null; }

export function setPortalClasses(c: string) {
  classes = c;
  if (node) node.className = `${classes} trsb-portal`;
}

export function portalRoot(): HTMLElement {
  if (!node || !node.isConnected) {
    node = document.createElement('div');
    node.className = `${classes} trsb-portal`;
    (parent ?? document.body).appendChild(node);
  }
  return node;
}
