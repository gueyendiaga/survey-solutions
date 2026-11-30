import { Component, input, output } from '@angular/core';

/** État vide : le compte HQ connecté n'a accès à aucun workspace actif. */
@Component({
  selector: 'app-no-workspace',
  standalone: true,
  templateUrl: './no-workspace.html',
  styleUrl: './no-workspace.css'
})
export class NoWorkspaceComponent {
  readonly username = input<string | null>(null);
  /** Vrai pendant la déconnexion. */
  readonly busy = input(false);
  readonly reconnect = output<void>();
}
