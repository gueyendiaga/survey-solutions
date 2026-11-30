import { HttpErrorResponse } from '@angular/common/http';
import { loginErrorMessage } from './login-page';

describe('loginErrorMessage', () => {
  it('signale des identifiants refusés par HQ', () => {
    expect(loginErrorMessage(new HttpErrorResponse({ status: 401 })))
      .toBe('Identifiant ou mot de passe incorrect.');
  });

  it('distingue un compte sans accès au workspace', () => {
    const message = loginErrorMessage(new HttpErrorResponse({
      status: 403,
      error: { code: 'HQ_ACCESS_DENIED', workspace: 'primary' }
    }));
    expect(message).toContain('n’a pas accès au workspace « primary »');
    expect(message).toContain('rôle API user');
  });

  it('ne confond pas un autre 403 (jeton CSRF) avec un refus HQ', () => {
    expect(loginErrorMessage(new HttpErrorResponse({ status: 403 })))
      .toBe('La connexion a échoué. Vérifiez vos identifiants et réessayez.');
  });
});
