Review the code I just wrote (check `git diff` and any new untracked files) as a strict senior engineer would on a fintech team.

- Look for correctness bugs first: money handling, concurrency, idempotency, transaction boundaries.
- Then point out missing tests and edge cases.
- Then mention readability.
Don't rewrite my code. Point to each problem with file:line, explain why it matters, and give me a hint so I can fix it myself.
