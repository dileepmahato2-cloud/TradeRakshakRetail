import { Route } from '@angular/router';
import { routes } from './app.routes';

/** Prompt 4: the moved pages and every old address that must still open something. */
const flat = (rs: Route[]): Route[] => rs.flatMap(r => [r, ...flat(r.children || [])]);
const find = (path: string) => flat(routes).find(r => r.path === path);

describe('Prompt 4 routes', () => {
  it('redirects every old address', () => {
    const expected: Record<string, string> = {
      'market-breadth': 'home', 'market-breadth/classic': 'home', 'market-health': 'home', 'market-health/intelligence': 'home',
      'market-health/sectors': 'sector-strength', 'stock-tracker': 'stock-upload/upload', 'stock-tracker/:view': 'stock-upload/:view',
      'stock-upload/picks': 'stock-upload/eligible/picks', 'stock-upload/market-data': 'data-warehouse/market-data',
    };
    for (const [from, to] of Object.entries(expected)) expect(find(from)?.redirectTo).withContext(from).toBe(to);
  });

  it('opens the new pages behind the right permission', () => {
    const perm = (p: string) => find(p)?.data?.['perm'];
    expect(perm('sector-strength')).toBe('tracker.view');
    expect(perm('stock-upload/:view')).toBe('stock_upload.view');
    expect(perm('stock-upload/eligible/picks')).toBe('stock_picks.view');
    expect(perm('data-warehouse/market-data')).toBe('data_warehouse.edit');
  });

  it('matches Stock Picks before the general Stock Upload page', () => {
    const paths = flat(routes).map(r => r.path);
    expect(paths.indexOf('stock-upload/eligible/picks')).toBeLessThan(paths.indexOf('stock-upload/:view'));
  });
});
