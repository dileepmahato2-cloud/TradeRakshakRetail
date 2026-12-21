import { Component } from '@angular/core';
import { StubScreenComponent } from '../access/stub-screen.component';

/** Quarantined stub - see docs/enhancement/stub-screens.md. Reads /agents. */
@Component({
  selector: 'app-agents',
  standalone: true,
  imports: [StubScreenComponent],
  template: `<app-stub-screen title="Agents" endpoint="/agents" />`,
})
export class AgentsComponent {}
