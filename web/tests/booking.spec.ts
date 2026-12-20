import { test, expect, type Page } from '@playwright/test';

async function login(page: Page, email: string) {
  await page.goto('/');
  await page.getByRole('button', { name: /sign in/i }).first().click();
  await page.getByLabel('Email address').fill(email);
  await page.getByLabel('Password').fill('seatsync-local-demo');
  await page.getByRole('dialog').getByRole('button', { name: 'Sign in', exact: false }).click();
  await expect(page.getByText(email)).toBeVisible();
}
async function selectA7(page: Page) { await page.getByRole('button', { name: /^A7, free$/ }).click(); }

test('two buyers compete, then the second books after cancellation', async ({ browser }) => {
  const first = await browser.newContext(); const second = await browser.newContext();
  const a = await first.newPage(); const b = await second.newPage();
  try {
    await Promise.all([login(a, 'buyer1@seatsync.local'), login(b, 'buyer2@seatsync.local')]);
    const event = '/#/events/10000000-0000-0000-0000-000000000001';
    await Promise.all([a.goto(event), b.goto(event)]);
    await Promise.all([selectA7(a), selectA7(b)]);
    await a.getByRole('button', { name: /continue to checkout/i }).click();
    await expect(a.getByText('Hold expires in',{exact:true})).toBeVisible();
    await b.getByRole('button', { name: /continue to checkout/i }).click();
    await expect(b.getByRole('status')).toContainText('A7');
    const before = await a.locator('.timer').innerText();
    await a.reload();
    await expect(a.getByText('Hold expires in',{exact:true})).toBeVisible();
    const after = await a.locator('.timer').innerText();
    const seconds = (value: string) => Number(value.slice(0, 2)) * 60 + Number(value.slice(3));
    expect(seconds(after)).toBeLessThanOrEqual(seconds(before));
    await a.getByRole('button', { name: /cancel hold/i }).click();
    await expect(a.getByRole('heading',{name:'Booking cancelled',exact:true})).toBeVisible();
    await expect(b.getByRole('button', { name: /^A7, free$/ })).toBeEnabled({ timeout: 10_000 });
    await selectA7(b);
    await b.getByRole('button', { name: /continue to checkout/i }).click();
    await expect(b.getByText('Hold expires in',{exact:true})).toBeVisible();
    await b.getByRole('button', { name: /cancel hold/i }).click();
  } finally { await first.close(); await second.close(); }
});

test('seat map is keyboard accessible on mobile', async ({ browser }) => {
  const context = await browser.newContext({ viewport: { width: 375, height: 812 } });
  const page = await context.newPage();
  try {
    await page.goto('/#/events/10000000-0000-0000-0000-000000000001');
    const seat=page.getByRole('button',{name:/^A8, free$/});
    await seat.focus(); await page.keyboard.press('Enter');
    await expect(page.getByRole('button',{name:/^A8, selected$/})).toHaveAttribute('aria-pressed','true');
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBeTruthy();
  } finally { await context.close(); }
});


test('discover filters events by category and venue', async ({ page }) => {
  await page.goto('/');
  await expect(page.getByRole('heading', { name: 'Upcoming events' })).toBeVisible();
  await page.getByRole('button', { name: 'Comedy', exact: true }).click();
  await expect(page.locator('.event-card')).toHaveCount(1);
  await expect(page.locator('.event-card')).toContainText('The Sunday Stand-up');
  await page.getByRole('button', { name: 'All events', exact: true }).click();
  await page.getByRole('searchbox', { name: 'Search events' }).fill('Northlight');
  await expect(page.locator('.event-card')).toHaveCount(1);
  await page.locator('.event-card').click();
  await expect(page.getByRole('heading', { name: 'Between the Lines' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'F12, free' })).toBeVisible();
});
