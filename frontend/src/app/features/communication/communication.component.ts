import { Component } from '@angular/core';
import { StubScreenComponent } from '../access/stub-screen.component';

/** Quarantined stub - see docs/enhancement/stub-screens.md. No controller serves this address,
 * so nothing is requested. */
@Component({
  selector: 'app-communication',
  standalone: true,
  imports: [StubScreenComponent],
  template: `<app-stub-screen title="Communication" endpoint="" />`,
})
export class CommunicationComponent {}
