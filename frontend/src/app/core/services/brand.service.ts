import { Injectable, signal } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { environment } from '../../../environments/environment';

/** The brand a page is drawn with (Phase 7). Looks only: market colours, the data chip and risk wording are never in it. */
export interface Brand {
  displayName: string; shortName?: string; tagline?: string;
  primary: string; accent: string; primaryInk: string; accentInk: string; theme?: string;
  loginHeading?: string; loginText?: string; supportEmail?: string; supportPhone?: string; termsUrl?: string; privacyUrl?: string;
  logoLight?: number | null; logoDark?: number | null; favicon?: number | null;
  hiddenMenu?: string[]; poweredBy: boolean; institute: boolean; published: boolean;
}

@Injectable({ providedIn: 'root' })
export class BrandService {
  readonly brand = signal<Brand | null>(null);
  private readonly base = environment.apiUrl;
  private defaultFavicon: string | null = null;

  constructor(private http: HttpClient) {}

  /** Before sign-in: the brand for the address this page was opened on. */
  loadPublic(): void {
    this.http.get<any>(`${this.base}/brand/public`).subscribe({ next: r => this.set(r?.data), error: () => {} });
  }

  /** After sign-in the access info carries the brand. */
  set(b: Brand | null | undefined): void {
    this.brand.set(b || null);
    this.apply(b && b.institute ? b : null);
  }

  logoUrl(id?: number | null): string | null { return id ? `${this.base}/brand/asset/${id}` : null; }

  /** Only a published institute brand changes colours; the platform keeps its own design tokens. */
  apply(b: Brand | null): void {
    const root = document.documentElement.style;
    const vars = ['--primary', '--primary-rgb', '--primary-hover', '--primary-grad', '--primary-grad-hover', '--primary-ink', '--accent', '--accent-rgb', '--brand-grad'];
    if (!b) { vars.forEach(v => root.removeProperty(v)); this.favicon(null); document.title = 'TradeRakshak™ v11.5'; return; }
    const rgb = (h: string) => [1, 3, 5].map(i => parseInt(h.slice(i, i + 2), 16)).join(' ');
    root.setProperty('--primary', b.primary);
    root.setProperty('--primary-rgb', rgb(b.primary));
    root.setProperty('--primary-hover', b.primary);
    root.setProperty('--primary-grad', b.primary);
    root.setProperty('--primary-grad-hover', b.primary);
    root.setProperty('--primary-ink', b.primaryInk);
    root.setProperty('--accent', b.accent);
    root.setProperty('--accent-rgb', rgb(b.accent));
    root.setProperty('--brand-grad', b.accent);
    document.title = b.displayName;
    this.favicon(this.logoUrl(b.favicon));
  }

  private favicon(url: string | null): void {
    let link = document.querySelector<HTMLLinkElement>("link[rel~='icon']");
    if (!link) { link = document.createElement('link'); link.rel = 'icon'; document.head.appendChild(link); }
    if (this.defaultFavicon === null) this.defaultFavicon = link.href || 'favicon.ico';
    link.href = url || this.defaultFavicon;
  }
}
