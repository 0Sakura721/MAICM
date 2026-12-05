import type { Page, Locator } from '@playwright/test';
import { DEFAULT_BRAND } from '@/lib/brand/brand-config';

/**
 * The hero logo, found by the alt text the brand config gives it.
 *
 * Read from `DEFAULT_BRAND` rather than hard-coded: this fork renames the
 * product, and a literal 'OpenMAIC' here silently turns every home-page test
 * into "element not found" the moment the name changes — which is exactly what
 * happened, and it kept `CI → E2E Tests (3/3)` red for a rename that was
 * working fine on screen.
 */
export const HERO_LOGO_SELECTOR = `img[alt="${DEFAULT_BRAND.productName}"]`;

export class HomePage {
  readonly page: Page;
  readonly logo: Locator;
  readonly textarea: Locator;
  readonly enterButton: Locator;

  constructor(page: Page) {
    this.page = page;
    this.logo = page.locator(HERO_LOGO_SELECTOR);
    this.textarea = page.locator('textarea');
    this.enterButton = page
      .getByRole('button', { name: /enter/i })
      .or(page.locator('button:has-text("进入课堂")'));
  }

  async goto() {
    await this.page.goto('/');
  }

  async fillRequirement(text: string) {
    await this.textarea.fill(text);
  }

  async submit() {
    await this.enterButton.click();
  }
}
