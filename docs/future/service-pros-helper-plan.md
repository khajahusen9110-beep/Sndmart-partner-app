# FUTURE: Service Pros (electrician, plumber ...) in the Helper section

Status: IDEA / PLAN ONLY. Nothing is built. Decided on 2026-11-30 to do it later.
Written from the real helper system at that date. Re-check the database before building, things may have moved.

## Why
- Customers need small home jobs (electric, plumbing, AC, cleaning, labour). We already have customers from delivery.
- Helper (hourly) is already built (bookings, categories, OTP, live location, advance payment, extension, rating, masked call)
  but it was OFF with 0 bookings and only one category ("Shop / Godown Hourly Helper").
- My honest rating at that time: about 5.5-6 out of 10. Small side income likely (about 60-65%), a delivery-sized business unlikely (about 15-20%).
  Real answer only comes from a 4 week pilot.

## Key ideas
1. Skilled jobs (electrician, plumber, AC) do NOT sell well as pure hourly. Use VISIT CHARGE + QUOTE the customer approves.
   Hourly stays for labour-like jobs (labour, cleaning, helper, queue).
2. Keep delivery partner and service pro separate in registration (different KYC, earnings, alerts), one app with a role.
3. Verification is mandatory for skilled categories (customer lets a stranger into the home).
4. Start small: 4 categories, 10-15 hand-onboarded pros, helper ON only in one city, measure for 4 weeks.

## Phase 1 scope
IN: role picker at registration (Delivery / Service Pro), service pro form + City Admin approval, 4 categories
(Electrician, Plumber, Labour/Helper, Cleaning), two pricing types (hourly, visit+quote), quote approve/decline in the customer app.
OUT (later): material handling, fixed packages, warranty, subscriptions, other cities, ranking by rating.

## Database
- delivery_partners (reuse the table): partner_kind (delivery|service|both), experience_years, own_tools, skill_proof_url, selfie_url.
  Existing: helper_enabled, helper_category_ids, aadhar_document_url, approval_status.
- helper_categories: pricing_type (hourly|visit_quote), visit_charge, visit_minutes, skilled, max_quote.
- helper_bookings: pricing_type, visit_charge, quote_amount, quote_note, quote_status (none|sent|approved|declined), quote_sent_at, quote_decided_at.
- Dispatch: delivery orders only to delivery/both; service bookings only to service/both with a matching category.
- Money: visit charge online in advance (as now); quote balance online after approval (reuse the extension payment way); commission on everything (now 20%).

## Booking flow (visit + quote category)
1. Customer picks category, writes the job, adds photos, pays the visit charge in advance.
2. Nearest matching pro gets the request (20 min expiry then refund, as now).
3. Pro arrives, customer gives start OTP, pro inspects.
4. Pro sends a quote in the app. Customer approves (pays the balance online, work starts) or declines (only the visit charge is kept, booking closes).
5. End OTP, rating, pro earning after commission.
Hourly categories keep today's flow without the quote step.

## Work list
- Partner app (biggest): role picker, service pro registration (category chips, experience, tools, ID + selfie + skill proof),
  service pro home (Helper only, no delivery tabs or cash ledger), booking card, Send quote screen, earnings.
- Customer app + website: category grid with "from Rs", booking form by pricing type, Kannada/English note
  "visit charge Rs X, final price after inspection, you approve", quote approve/decline card, payment, rating.
- City Admin: category setup (pricing type, visit charge, max quote), approval with documents viewer, bookings list, per-category ON/OFF.
- Server: quote send / approve / decline functions, dispatch filter, refund rules (no-show, decline).
- Safety: no skilled booking without verification, masked calls (built), live location (built), support number, terms.

## Risks and answers
- Pro sends a huge quote -> max_quote flag + customer warning.
- Pro no-show -> refund the advance + strike.
- Customer will not pay after the job -> work starts only after approval and online payment.
- Defects or damage -> 48 hour dispute window, photo evidence.
- A pro who does delivery and helper -> partner_kind = both, separate alerts and ledgers.

## Test and rollout
- Rollback SQL tests (quote flow, decline, refund, dispatch filter), unit tests, compile; real phone test by the owner and 2-3 pros.
- Helper is OFF today. Turn ON for one city with 10-15 hand-onboarded pros.
- Weekly numbers: bookings per day, completion %, repeat bookings, complaints.
  Grow if about 3-5 or more bookings/day with good ratings; stay small if under about 1/day.

## Open decisions (ask the owner before building)
1. Are the 4 categories right? 2. Visit charge (e.g. Rs 149) and refund if no work? 3. max_quote? 4. Commission 20% or lower (e.g. 15%) to attract pros?
5. Documents: ID + selfie required, skill proof required or optional? 6. Are 10-15 pros ready for the pilot?

## Size (rough)
Database medium, partner app large, customer app + website medium, City Admin medium, testing medium. Can be split in 3 parts:
(1) database + dispatch, (2) partner app, (3) customer side.
