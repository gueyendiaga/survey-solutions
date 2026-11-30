import { ComponentFixture, TestBed } from '@angular/core/testing';
import { WorkspaceSwitcherComponent } from './workspace-switcher';

describe('WorkspaceSwitcherComponent', () => {
  let fixture: ComponentFixture<WorkspaceSwitcherComponent>;
  let element: HTMLElement;
  let chosen: string[];

  function setup(count: number): void {
    const workspaces = Array.from({ length: count }, (_, index) => index === 1
      ? { name: 'rvagrspil', displayName: 'Recensement des véhicules' }
      : { name: `ws${index}`, displayName: index === 0 ? 'endes' : `Enquête ${index}` });
    fixture = TestBed.createComponent(WorkspaceSwitcherComponent);
    fixture.componentRef.setInput('workspaces', workspaces);
    fixture.componentRef.setInput('current', 'ws0');
    chosen = [];
    fixture.componentInstance.workspaceChange.subscribe((name) => chosen.push(name));
    fixture.detectChanges();
    element = fixture.nativeElement as HTMLElement;
  }

  function open(): void {
    element.querySelector<HTMLButtonElement>('.trigger')!.click();
    fixture.detectChanges();
  }

  it('affiche le workspace courant et change de workspace', () => {
    setup(2);
    expect(element.querySelector('.trigger')?.textContent).toContain('endes');

    open();
    const options = element.querySelectorAll<HTMLButtonElement>('.option');
    expect(options.length).toBe(2);
    expect(options[0].getAttribute('aria-selected')).toBe('true');
    options[1].click();
    fixture.detectChanges();

    expect(chosen).toEqual(['rvagrspil']);
    expect(element.querySelector('.panel')).toBeNull();
  });

  it('ne réémet pas le workspace déjà sélectionné', () => {
    setup(2);
    open();
    element.querySelector<HTMLButtonElement>('.option.selected')!.click();
    expect(chosen).toEqual([]);
  });

  it('filtre une longue liste, sans tenir compte des accents', () => {
    setup(8);
    open();
    const search = element.querySelector<HTMLInputElement>('input[type="search"]')!;
    search.value = 'vehicules';
    search.dispatchEvent(new Event('input'));
    fixture.detectChanges();

    const options = element.querySelectorAll('.option');
    expect(options.length).toBe(1);
    expect(options[0].textContent).toContain('Recensement des véhicules');
  });

  it('se ferme avec Échap', () => {
    setup(2);
    open();
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }));
    fixture.detectChanges();
    expect(element.querySelector('.panel')).toBeNull();
  });
});
