import { Component } from '@angular/core';
import { StubScreenComponent } from '../access/stub-screen.component';

/** Quarantined stub - see docs/enhancement/stub-screens.md. Reads /strategies. */
@Component({
  selector: 'app-strategy',
  standalone: true,
  imports: [StubScreenComponent],
  template: `<app-stub-screen title="Strategies" endpoint="/strategies" />`,
})
export class StrategyComponent {}
