import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { configureModule, StrategyBuilder, type StrategyBuilderOptions } from '../StrategyBuilder';
import { navigate } from '../store/router';
import { setPortalParent } from '../ui/portal';
import tokensCss from '../styles/tokens.css?inline';
import appCss from '../styles/app.css?inline';

export interface MountOptions extends StrategyBuilderOptions {
  /**
   * true (default): render inside a Shadow DOM, so the host's CSS classes (Bootstrap .btn, .card,
   * .modal, .toast …) cannot reach the module and the module's CSS cannot reach the host.
   * Theme variables (--bs-primary, --primary-color …) and the host font still pass through.
   * false: render into the page directly (styles stay scoped under .trsb).
   */
  isolate?: boolean;
}

export interface MountedStrategyBuilder {
  /** Go to a screen, e.g. "#create" or "#paper". */
  navigate: (route: string) => void;
  unmount: () => void;
}

const CSS = `${tokensCss}\n${appCss}\n:host { display: block; }`;

function injectGlobalStyles() {
  if (document.getElementById('trsb-styles')) return;
  const style = document.createElement('style');
  style.id = 'trsb-styles';
  style.textContent = CSS;
  document.head.appendChild(style);
}

/** Renders the Strategy Builder into an element of any web page (React, Angular, PHP, jQuery, plain HTML …). */
export function mountStrategyBuilder(target: HTMLElement | string, options: MountOptions = {}): MountedStrategyBuilder {
  const host = typeof target === 'string' ? document.querySelector<HTMLElement>(target) : target;
  if (!host) throw new Error(`Strategy Builder: mount target "${String(target)}" not found`);
  const { isolate = true, ...opts } = options;
  let container: HTMLElement = host;
  if (isolate && typeof host.attachShadow === 'function') {
    const shadow = host.shadowRoot ?? host.attachShadow({ mode: 'open' });
    shadow.replaceChildren();
    const style = document.createElement('style');
    style.textContent = CSS;
    container = document.createElement('div');
    shadow.append(style, container);
    setPortalParent(shadow);
  } else {
    injectGlobalStyles();
    setPortalParent(document.body);
  }
  configureModule({ embedded: true, ...opts });
  const root = createRoot(container);
  root.render(<StrictMode><StrategyBuilder embedded hostElement={host} {...opts} /></StrictMode>);
  return { navigate, unmount: () => root.unmount() };
}
