import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { CatalogService } from './catalog.service';
import { dashboardResponse, questionnairesResponse } from '../../testing/fixtures';

describe('CatalogService', () => {
  let catalog: CatalogService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    catalog = TestBed.inject(CatalogService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('trouve un questionnaire sans attendre les indicateurs du tableau de bord', () => {
    let found: string | undefined;
    catalog.find(questionnairesResponse()[0].QuestionnaireId, 1)
      .subscribe((questionnaire) => found = questionnaire?.title);

    http.expectOne('/api/questionnaires').flush(questionnairesResponse());
    http.expectNone('/api/dashboard');

    expect(found).toBe('Test questionnaire');
    expect(catalog.dashboard()).toBeNull();
  });

  it('ignore une réponse arrivée après un changement de workspace', () => {
    catalog.refresh();
    const stale = http.expectOne('/api/dashboard');

    catalog.reset();
    stale.flush(dashboardResponse());

    expect(catalog.dashboard()).toBeNull();
    expect(catalog.questionnaires()).toEqual([]);
    expect(catalog.loading()).toBeFalse();
  });
});
