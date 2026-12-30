# Site survey (M0 spike) — 3 Dec 2026

Plain `GET` with an honest User-Agent, `Accept-Language: uz,ru;q=0.9,en;q=0.8`, gzip, no login, no browser cookies.
One product page per shop was saved to `src/test/resources/sites/<domain>/` (more should be added over time).

| Shop | Raw HTML has price? | Title | Image | 3-month nasiya | Notes / adapter |
|---|---|---|---|---|---|
| **Uzum Market** (`uzum.uz/ru/product/...?skuId=`) | ✅ JSON-LD `ProductGroup` → `hasVariant[]` → `Offer.price` per SKU; also `product:price:amount` meta | ✅ `h1` / JSON-LD name | ✅ `og:image` (`images.uzum.uz`, actually WebP) | ✅ segmented control `month="3" text="151 200 сум"` | First request redirects through `id.uzum.uz` and sets cookies; the fetcher keeps an in-memory cookie jar. robots.txt disallows `/product/` **without** a language prefix — always use `/ru/` or `/uz/` URLs. `priceSpecification` also lists the "with Uzum card" price (kept as an *Other price* option). |
| **Mediapark** (`mediapark.uz/products/view/...`) | ✅ JSON-LD `Product/Offer` (`price: 2059000`, `UZS`, `InStock`) | ✅ | ✅ `og:image` (PNG served as `.webp`) | ❌ not in raw HTML (shown as —) | Generic JSON-LD is enough. |
| **Asaxiy** (`asaxiy.uz/product/<slug>`) | ✅ JSON-LD `Product/Offer` | ✅ | ✅ `og:image` (WebP) | ✅ text like `2 941 800 so'm x 3 oy` | Page also shows installment rows of *recommended* products ("47 300 so'm x 3 oy") — rejected by the 30–60 % plausibility guard. `OfferShippingDetails` carries `MonetaryAmount` (shipping) — never used as cash. |
| **OLX.uz** (`olx.uz/d/obyavlenie/...`) | ⚠️ depends on the ad. JSON-LD `Product/Offer` for priced ads; service ads use `@type: Service` with prices only in free text | ✅ | ✅ `olxcdn.com:443` | — (classifieds) | For free-text ads the bot shows candidates / manual entry instead of guessing. |
| **Texnomart** (`texnomart.uz/ru/product/detail/<id>`) | ❌ SPA shell (≈32 KB), prices rendered by JavaScript | ❌ | ❌ | ❌ | Needs a JSON adapter; its public API path is disallowed in robots.txt (`/ru/api`). Not implemented — the bot offers **manual price entry** and says the site needs an adapter. |

Image formats: most shops serve WebP (sometimes with a misleading extension) → `imageio-webp` (TwelveMonkeys, pure Java) is bundled.

Rate limits used: one request per domain at a time, ≥ 20 s between requests per domain, domain-wide backoff 15 → 240 min on 403/429/CAPTCHA.
