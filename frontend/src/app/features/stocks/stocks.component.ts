import { Component } from '@angular/core';
import { StubScreenComponent } from '../access/stub-screen.component';

/** Quarantined stub - see docs/enhancement/stub-screens.md. Reads /tracker/stocks. */
@Component({
  selector: 'app-stocks',
  standalone: true,
  imports: [StubScreenComponent],
  template: `<app-stub-screen title="Stocks" endpoint="/tracker/stocks" />`,
})
export class StocksComponent {}
