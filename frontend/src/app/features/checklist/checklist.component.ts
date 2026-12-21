import { Component } from '@angular/core';
import { StubScreenComponent } from '../access/stub-screen.component';

/** Quarantined stub - see docs/enhancement/stub-screens.md. Reads /trading/checklists. */
@Component({
  selector: 'app-checklist',
  standalone: true,
  imports: [StubScreenComponent],
  template: `<app-stub-screen title="Trading checklists" endpoint="/trading/checklists" />`,
})
export class ChecklistComponent {}
