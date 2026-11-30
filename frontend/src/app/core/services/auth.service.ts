import { HttpClient, HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { Injectable, computed, inject, signal } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { Observable, catchError, map, of, shareReplay, switchMap, tap, throwError, timeout } from 'rxjs';

export interface Workspace {
  name: string;
  displayName: string;
}

export interface AuthSession {
  authenticated: boolean;
  username: string | null;
  canReviewInterviews: boolean;
  /** Workspace HQ courant (null : aucun workspace accessible, ou HQ sans workspaces). */
  workspace?: string | null;
  /** Workspaces accessibles (null : HQ sans workspaces, le workspace configuré s'applique). */
  workspaces?: Workspace[] | null;
}

const WORKSPACE_PREFERENCE = 'survey-analytics:workspace:';
const ANONYMOUS: AuthSession = { authenticated: false, username: null, canReviewInterviews: false };

type AuthPhase = 'checking' | 'anonymous' | 'authenticated';

@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly http = inject(HttpClient);
  readonly phase = signal<AuthPhase>('checking');
  readonly username = signal<string | null>(null);
  readonly connectionError = signal('');
  readonly workspace = signal<string | null>(null);
  /** null : HQ sans workspaces (pas de sélecteur) ; [] : compte sans aucun workspace. */
  readonly workspaces = signal<Workspace[] | null>(null);
  /** Nom affiché du workspace courant. */
  readonly workspaceLabel = computed(() => {
    const current = this.workspace();
    return this.workspaces()?.find((item) => item.name === current)?.displayName ?? current;
  });
  readonly hasNoWorkspace = computed(() => this.workspaces()?.length === 0);
  private sessionCheck$: Observable<AuthSession> | null = null;

  ensureSession(): Observable<AuthSession> {
    if (!this.sessionCheck$) {
      this.sessionCheck$ = this.http.get('/api/auth/csrf').pipe(
        switchMap(() => this.http.get<AuthSession>('/api/auth/session')),
        timeout({ first: 5000 }),
        tap((session) => this.applySession(session)),
        catchError(() => {
          this.username.set(null);
          this.phase.set('anonymous');
          this.connectionError.set('Impossible de contacter le serveur. Vérifiez votre connexion puis réessayez.');
          return of({ authenticated: false, username: null, canReviewInterviews: false });
        }),
        shareReplay(1)
      );
    }
    return this.sessionCheck$;
  }

  login(username: string, password: string): Observable<void> {
    this.connectionError.set('');
    return this.http.get('/api/auth/csrf').pipe(
      switchMap(() => this.http.post<AuthSession>('/api/auth/login', { username, password })),
      switchMap((session) => this.http.get('/api/auth/csrf').pipe(
        tap(() => {
          this.applySession(session);
          this.sessionCheck$ = of(session);
        }),
        // Revient sur le dernier workspace choisi par cet utilisateur, s'il y a toujours accès.
        switchMap(() => this.restorePreferredWorkspace(session))
      )),
      map(() => undefined),
      catchError((error: unknown) => {
        if (error instanceof HttpErrorResponse && error.status === 503) {
          this.connectionError.set('Survey Solutions HQ est indisponible. Réessayez plus tard.');
        }
        return throwError(() => error);
      })
    );
  }

  logout(): Observable<void> {
    return this.http.get('/api/auth/csrf').pipe(
      switchMap(() => this.http.post<void>('/api/auth/logout', {})),
      tap(() => {
        this.applySession(ANONYMOUS);
        this.sessionCheck$ = of(ANONYMOUS);
      })
    );
  }

  /** Change le workspace courant de la session ; les données affichées doivent être rechargées. */
  selectWorkspace(name: string): Observable<void> {
    return this.http.get('/api/auth/csrf').pipe(
      switchMap(() => this.http.put<AuthSession>('/api/workspaces/current', { name })),
      tap((session) => {
        this.applySession(session);
        this.sessionCheck$ = of(session);
        this.rememberWorkspace(session);
      }),
      map(() => undefined)
    );
  }

  private restorePreferredWorkspace(session: AuthSession): Observable<void> {
    const preferred = readPreference(session.username);
    const available = session.workspaces ?? [];
    if (!preferred || preferred === session.workspace || !available.some((item) => item.name === preferred)) {
      return of(undefined);
    }
    // Un échec n'empêche pas la connexion : le premier workspace reste sélectionné.
    return this.selectWorkspace(preferred).pipe(catchError(() => of(undefined)));
  }

  private rememberWorkspace(session: AuthSession): void {
    if (!session.username || !session.workspace) {
      return;
    }
    try {
      window.localStorage.setItem(WORKSPACE_PREFERENCE + session.username, session.workspace);
    } catch {
      // Stockage indisponible (navigation privée) : le premier workspace sera repris.
    }
  }

  expireSession(): void {
    this.applySession(ANONYMOUS);
    this.sessionCheck$ = of(ANONYMOUS);
  }

  private applySession(session: AuthSession): void {
    if (session.authenticated) {
      this.username.set(session.username);
      this.workspace.set(session.workspace ?? null);
      this.workspaces.set(session.workspaces ?? null);
      this.phase.set('authenticated');
      this.connectionError.set('');
    } else {
      this.username.set(null);
      this.workspace.set(null);
      this.workspaces.set(null);
      this.phase.set('anonymous');
    }
  }
}

export const authExpiryInterceptor: HttpInterceptorFn = (request, next) => {
  if (!request.url.startsWith('/api/') || request.url.startsWith('/api/auth/')) {
    return next(request);
  }
  const auth = inject(AuthService);
  const router = inject(Router);
  return next(request).pipe(catchError((error: unknown) => {
    if (error instanceof HttpErrorResponse && error.status === 401) {
      auth.expireSession();
      // Plusieurs requêtes peuvent échouer en même temps : une seule redirection, sans
      // imbriquer /login dans son propre returnUrl.
      if (!router.url.startsWith('/login')) {
        void router.navigate(['/login'], { queryParams: { returnUrl: router.url } });
      }
    }
    return throwError(() => error);
  }));
};

export const authGuard: CanActivateFn = (_route, state) => {
  const auth = inject(AuthService);
  const router = inject(Router);
  return auth.ensureSession().pipe(
    map((session) => session.authenticated
      ? true
      : router.createUrlTree(['/login'], { queryParams: { returnUrl: state.url } }))
  );
};

const RELOAD_MARKER = 'survey-analytics:chunk-reload';

/** Fichier JS introuvable : l'application a été redéployée depuis l'ouverture de l'onglet. */
export function isStaleBundleError(error: unknown): boolean {
  const text = error instanceof Error ? `${error.name} ${error.message}` : String(error ?? '');
  return /ChunkLoadError|Loading chunk|dynamically imported module|Importing a module script failed|MIME type/i.test(text);
}

/**
 * Gestionnaire d'erreur de navigation : après un redéploiement, recharge la page complète vers
 * la destination demandée pour récupérer la nouvelle version (une seule fois, pour éviter une boucle).
 */
export function reloadOnStaleBundle(
  error: unknown,
  targetUrl: string,
  storage: Storage | null = safeSession(),
  reload: (url: string) => void = (url) => window.location.assign(url)
): boolean {
  if (!isStaleBundleError(error)) {
    return false;
  }
  if (storage?.getItem(RELOAD_MARKER) === targetUrl) {
    storage.removeItem(RELOAD_MARKER);
    return false;
  }
  storage?.setItem(RELOAD_MARKER, targetUrl);
  reload(targetUrl);
  return true;
}

/** Navigation réussie : le rechargement éventuel a fonctionné, on oublie le marqueur. */
export function clearStaleBundleMarker(storage: Storage | null = safeSession()): void {
  storage?.removeItem(RELOAD_MARKER);
}

function readPreference(username: string | null): string | null {
  if (!username) {
    return null;
  }
  try {
    return window.localStorage.getItem(WORKSPACE_PREFERENCE + username);
  } catch {
    return null;
  }
}

function safeSession(): Storage | null {
  try {
    return window.sessionStorage;
  } catch {
    return null;
  }
}
