import { Component, ElementRef, HostListener, computed, inject, input, output, signal } from '@angular/core';
import { Workspace } from '../../../core/services/auth.service';

/**
 * Sélecteur du workspace HQ courant, dans le menu latéral. La liste se filtre au clavier quand
 * le compte a beaucoup de workspaces.
 */
@Component({
  selector: 'app-workspace-switcher',
  standalone: true,
  templateUrl: './workspace-switcher.html',
  styleUrl: './workspace-switcher.css'
})
export class WorkspaceSwitcherComponent {
  private readonly host = inject(ElementRef<HTMLElement>);

  readonly workspaces = input.required<Workspace[]>();
  readonly current = input<string | null>(null);
  /** Vrai pendant le changement : le sélecteur est désactivé. */
  readonly busy = input(false);
  readonly collapsed = input(false);
  readonly workspaceChange = output<string>();

  protected readonly open = signal(false);
  protected readonly query = signal('');
  protected readonly searchable = computed(() => this.workspaces().length > 6);
  protected readonly currentWorkspace = computed(() =>
    this.workspaces().find((item) => item.name === this.current()) ?? null);
  protected readonly visible = computed(() => {
    const query = normalize(this.query());
    return query
      ? this.workspaces().filter((item) => normalize(`${item.displayName} ${item.name}`).includes(query))
      : this.workspaces();
  });

  protected toggle(): void {
    if (this.busy()) {
      return;
    }
    this.open.update((value) => !value);
    this.query.set('');
  }

  protected choose(workspace: Workspace): void {
    this.open.set(false);
    if (workspace.name !== this.current()) {
      this.workspaceChange.emit(workspace.name);
    }
  }

  protected initials(workspace: Workspace | null): string {
    const label = (workspace?.displayName || workspace?.name || '?').trim();
    const words = label.split(/[\s_-]+/).filter(Boolean);
    return (words.length > 1 ? words[0][0] + words[1][0] : label.slice(0, 2)).toUpperCase();
  }

  @HostListener('document:click', ['$event'])
  protected closeOnOutsideClick(event: MouseEvent): void {
    if (this.open() && !this.host.nativeElement.contains(event.target as Node)) {
      this.open.set(false);
    }
  }

  @HostListener('document:keydown.escape')
  protected closeOnEscape(): void {
    this.open.set(false);
  }
}

function normalize(value: string): string {
  return value.normalize('NFD').replace(/[̀-ͯ]/g, '').toLowerCase().trim();
}
