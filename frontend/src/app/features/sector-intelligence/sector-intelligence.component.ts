import { Component } from '@angular/core';
import { StubScreenComponent } from '../access/stub-screen.component';

/** Quarantined stub - see docs/enhancement/stub-screens.md. Reads /sector-intelligence. */
@Component({
  selector: 'app-sector-intelligence',
  standalone: true,
  imports: [StubScreenComponent],
  template: `<app-stub-screen title="Sector performance" endpoint="/sector-intelligence" />`,
})
export class SectorIntelligenceComponent {}
