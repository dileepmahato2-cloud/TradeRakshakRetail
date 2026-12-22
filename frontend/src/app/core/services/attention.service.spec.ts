import { TestBed } from '@angular/core/testing';
import { of } from 'rxjs';
import { ApiService } from './api.service';
import { AttentionService } from './attention.service';

/** The pop-up opened once a day per browser, so a finding that arrived later was never shown. */
describe('AttentionService', () => {
  let items: any[];
  let s: AttentionService;
  const row = (id: number) => ({ id, symbol: 'PENIND' });

  beforeEach(() => {
    localStorage.removeItem('tr.attention.shown.1'); localStorage.removeItem('tr.attention.shown.2');
    items = [row(1)];
    TestBed.configureTestingModule({ providers: [{ provide: ApiService, useValue: { get: () => of({ data: { items } }) } }] });
    s = TestBed.inject(AttentionService);
  });

  it('opens once for the same findings, and again when a new one arrives', () => {
    s.load(1); expect(s.open()).toBeTrue();
    s.open.set(false); s.load(1); expect(s.open()).toBeFalse();
    items = [row(1), row(2)]; s.load(1); expect(s.open()).toBeTrue();
  });

  it('opens for a second login on the same browser, and on request', () => {
    s.load(1); s.open.set(false);
    s.load(2); expect(s.open()).toBeTrue();
    s.open.set(false); s.show(); expect(s.open()).toBeTrue();
  });
});
