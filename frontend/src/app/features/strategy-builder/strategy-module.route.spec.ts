import { UrlSegment } from '@angular/router';
import { strategyModuleMatcher } from './strategy-module.route';

const match = (url: string) =>
  strategyModuleMatcher(url.split('/').filter(Boolean).map(p => new UrlSegment(p, {})), null as any, null as any);

describe('strategyModuleMatcher', () => {
  it('takes the Strategy Builder and its screens', () => {
    // The bare address belongs to the screener's own route (see the matcher's comment), so it is not claimed here.
    expect(match('/strategy-builder')).toBeNull();
    for (const s of ['strategies', 'create', 'backtest', 'runs', 'results', 'compare', 'optimize', 'paper']) {
      expect(match('/strategy-builder/' + s)!.posParams!['screen'].path).withContext(s).toBe(s);
    }
    expect(match('/strategy-builder/results/R12')!.posParams!['id'].path).toBe('R12');
  });

  it('leaves other addresses to the redirects', () => {
    for (const u of ['/strategy-builder/scanner', '/strategy-builder/canvas', '/strategy-builder/classic',
                     '/strategy-builder/edit/7', '/strategy-builder/create/1/2', '/strategy-tester', '/stock-tracker']) {
      expect(match(u)).withContext(u).toBeNull();
    }
  });
});
