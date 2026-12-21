import { Component } from '@angular/core';
import { StubScreenComponent } from '../access/stub-screen.component';

/** Quarantined stub - see docs/enhancement/stub-screens.md. No controller serves this address,
 * so nothing is requested. */
@Component({
  selector: 'app-options',
  standalone: true,
  imports: [StubScreenComponent],
  template: `<app-stub-screen title="Options" endpoint="" />`,
})
export class OptionsComponent {}
