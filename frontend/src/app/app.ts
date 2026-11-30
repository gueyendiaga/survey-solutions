import {NgOptimizedImage, registerLocaleData} from '@angular/common';
import localeFr from '@angular/common/locales/fr';
import { Component, computed, inject, signal } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { filter, map, tap } from 'rxjs';
import { NavigationEnd, Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { CatalogService } from './core/services/catalog.service';
import { AuthService, clearStaleBundleMarker } from './core/services/auth.service';
import { WorkspaceSwitcherComponent } from './shared/components/workspace-switcher/workspace-switcher';
import { NoWorkspaceComponent } from './shared/components/no-workspace/no-workspace';

registerLocaleData(localeFr);

/**
 * Coquille de l'application : menu latéral et zone de contenu routée. Toute la logique métier
 * vit dans les pages (tableau de bord, questionnaires, questionnaire ouvert).
 */
@Component({
  selector: 'app-root',
  imports: [RouterOutlet, RouterLink, RouterLinkActive, NgOptimizedImage, WorkspaceSwitcherComponent, NoWorkspaceComponent],
  templateUrl: './app.html',
  styleUrl: './app.css'
})
export class App {
  protected readonly catalog = inject(CatalogService);
  protected readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly onLoginPage = toSignal(
    this.router.events.pipe(
      filter((event): event is NavigationEnd => event instanceof NavigationEnd),
      tap(() => clearStaleBundleMarker()),
      map((event) => isLoginUrl(event.urlAfterRedirects))
    ),
    { initialValue: isLoginUrl(this.router.url) }
  );
  /**
   * Le menu latéral n'apparaît que pour une session ouverte et hors de la page de connexion :
   * même si l'état de session et la route divergent un instant, la connexion reste plein écran.
   */
  protected readonly showShell = computed(() => this.auth.phase() === 'authenticated' && !this.onLoginPage());
  protected sidebarCollapsed = false;
  protected logoutError = false;

  protected logout(): void {
    this.logoutError = false;
    this.auth.logout().subscribe({
      next: () => void this.router.navigate(['/login']),
      error: () => this.logoutError = true
    });
  }

  protected readonly workspaceBusy = signal(false);
  protected readonly workspaceError = signal<string | null>(null);
  protected readonly reconnecting = signal(false);

  /** Change de workspace puis recharge les données de la page affichée. */
  protected changeWorkspace(name: string): void {
    if (this.workspaceBusy()) {
      return;
    }
    this.workspaceBusy.set(true);
    this.workspaceError.set(null);
    this.auth.selectWorkspace(name).subscribe({
      next: () => {
        this.workspaceBusy.set(false);
        this.catalog.reset();
        const path = this.router.url.split(/[?#]/)[0];
        if (path === '/') {
          this.catalog.refresh();
        } else if (path === '/questionnaires') {
          this.catalog.reloadQuestionnaires();
        } else {
          // Un questionnaire ouvert appartient à l'ancien workspace : retour au catalogue.
          void this.router.navigate(['/questionnaires']);
        }
      },
      error: () => {
        this.workspaceBusy.set(false);
        this.workspaceError.set('Impossible de changer de workspace. Réessayez.');
      }
    });
  }

  /** Compte sans workspace : une nouvelle connexion recharge la liste depuis HQ. */
  protected reconnect(): void {
    this.reconnecting.set(true);
    this.auth.logout().subscribe({
      next: () => {
        this.reconnecting.set(false);
        void this.router.navigate(['/login']);
      },
      error: () => {
        this.reconnecting.set(false);
        this.logoutError = true;
      }
    });
  }

  protected toggleSidebar(): void {
    this.sidebarCollapsed = !this.sidebarCollapsed;
  }
}

function isLoginUrl(url: string): boolean {
  return url === '/login' || url.startsWith('/login?') || url.startsWith('/login#');
}
