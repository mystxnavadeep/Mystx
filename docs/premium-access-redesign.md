# Premium access redesign
- Home: premium access card with live status, remaining pass time and progress, Pro and rewarded choices. Existing setup and navigation preserved.
- Rewarded unlock: clear choice of Pro or one completed video for six hours. No autoplay. BYOK remains necessary for ad-pass AI calls.
- Pro: monthly default, explicit six-month savings, live prices/limits, existing UPI verification.
- Inline, Process Text and Quick Explain cache hits respect expired access. Existing command runner and reward completion logic retained.
- No price, pass duration, backend entitlement, payment recipient or ad SDK changes. Local utility/clipboard/setup behavior unchanged.
- Google Play distribution requires compliant billing or applicable approved alternative billing. Existing UPI path is not a new Play Billing implementation.
- QA: compile, test small screens, active/expired pass, rewarded failure/completion, active Pro, cached responses, pending UTR and server price updates. Local gate is not tamper-proof; backend verification remains necessary.
