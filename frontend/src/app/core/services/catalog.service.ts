import { Injectable, inject, signal } from '@angular/core';
import { Observable, map, of, shareReplay, tap, catchError, finalize } from 'rxjs';
import { DashboardApiService } from './dashboard-api.service';
import { Dashboard, Questionnaire } from '../models/dashboard.models';

/**
 * Catalogue des questionnaires et indicateurs globaux, partagé par le tableau de bord, la page
 * Questionnaires, le menu latéral et la page d'un questionnaire (accès direct par URL).
 *
 * <p>La liste des questionnaires se charge seule (un appel léger) : seul le tableau de bord
 * demande les indicateurs globaux, qui lisent toutes les interviews dans HQ.
 */
@Injectable({ providedIn: 'root' })
export class CatalogService {
  private readonly api = inject(DashboardApiService);

  readonly dashboard = signal<Dashboard | null>(null);
  readonly questionnaires = signal<Questionnaire[]>([]);
  readonly loading = signal(false);
  readonly error = signal<string | null>(null);
  /** Questionnaire filtrant le tableau de bord (« id$version »), vide pour tous. */
  readonly selectedKey = signal('');

  private pending: Observable<Questionnaire[]> | null = null;
  /** Incrémenté à chaque changement de workspace : les réponses d'avant sont ignorées. */
  private generation = 0;

  static key(questionnaire: Pick<Questionnaire, 'questionnaireId' | 'version'>): string {
    return `${questionnaire.questionnaireId}$${questionnaire.version}`;
  }

  /** Recharge le catalogue et les indicateurs (filtrés par le questionnaire choisi, le cas échéant). */
  refresh(): void {
    const selected = this.questionnaires().find((item) => CatalogService.key(item) === this.selectedKey());
    const generation = this.generation;
    this.loading.set(true);
    this.error.set(null);
    this.dashboard.set(null);
    this.pending = null;
    this.api.dashboard(selected?.questionnaireId, selected?.version).subscribe({
      next: (dashboard) => {
        if (generation !== this.generation) {
          return;
        }
        this.dashboard.set(dashboard);
        this.questionnaires.set(dashboard.questionnaires);
        if (!dashboard.questionnaires.some((item) => CatalogService.key(item) === this.selectedKey())) {
          this.selectedKey.set('');
        }
        this.loading.set(false);
      },
      error: () => {
        if (generation !== this.generation) {
          return;
        }
        this.loading.set(false);
        this.error.set('Impossible de charger les données. Vérifiez la connexion à HQ et les permissions du compte API.');
      }
    });
  }

  /** Recharge uniquement la liste des questionnaires (page Questionnaires). */
  reloadQuestionnaires(): void {
    const generation = this.generation;
    this.loading.set(true);
    this.error.set(null);
    this.pending = null;
    this.api.questionnaires().subscribe({
      next: (questionnaires) => {
        if (generation !== this.generation) {
          return;
        }
        this.questionnaires.set(questionnaires);
        this.loading.set(false);
      },
      error: () => {
        if (generation !== this.generation) {
          return;
        }
        this.loading.set(false);
        this.error.set('Impossible de charger les questionnaires depuis HQ.');
      }
    });
  }

  /** Filtre le tableau de bord sur un questionnaire ; la liste complète reste disponible. */
  selectQuestionnaire(key: string): void {
    this.selectedKey.set(key);
    const questionnaire = this.questionnaires().find((item) => CatalogService.key(item) === key);
    if (!key || !questionnaire) {
      this.refresh();
      return;
    }
    const generation = this.generation;
    this.loading.set(true);
    this.error.set(null);
    this.dashboard.set(null);
    this.api.dashboard(questionnaire.questionnaireId, questionnaire.version).subscribe({
      next: (dashboard) => {
        if (generation !== this.generation) {
          return;
        }
        this.dashboard.set(dashboard);
        this.loading.set(false);
      },
      error: () => {
        if (generation !== this.generation) {
          return;
        }
        this.loading.set(false);
        this.error.set('Impossible de charger les indicateurs de ce questionnaire.');
      }
    });
  }

  /**
   * Charge la liste des questionnaires une seule fois (accès direct à l'URL d'un questionnaire).
   * N'attend pas les indicateurs globaux du tableau de bord.
   */
  ensureLoaded(): Observable<Questionnaire[]> {
    if (this.questionnaires().length) {
      return of(this.questionnaires());
    }
    if (!this.pending) {
      const generation = this.generation;
      this.loading.set(true);
      this.pending = this.api.questionnaires().pipe(
        tap((questionnaires) => {
          if (generation === this.generation) {
            this.questionnaires.set(questionnaires);
          }
        }),
        catchError(() => {
          if (generation === this.generation) {
            this.error.set('Impossible de charger les questionnaires depuis HQ.');
            this.pending = null;
          }
          return of([] as Questionnaire[]);
        }),
        finalize(() => {
          if (generation === this.generation) {
            this.loading.set(false);
          }
        }),
        shareReplay(1)
      );
    }
    return this.pending;
  }

  find(questionnaireId: string, version: number): Observable<Questionnaire | null> {
    return this.ensureLoaded().pipe(
      map((questionnaires) => questionnaires.find((item) =>
        item.questionnaireId.toLowerCase() === questionnaireId.toLowerCase() && item.version === version) ?? null)
    );
  }

  /** Oublie le catalogue (changement de workspace) : les pages le rechargeront. */
  reset(): void {
    this.generation++;
    this.pending = null;
    this.dashboard.set(null);
    this.questionnaires.set([]);
    this.selectedKey.set('');
    this.error.set(null);
    this.loading.set(false);
  }
}
