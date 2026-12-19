# M10 — Break classifier exam

**How:** `ClassifierEval` (opt-in: `./mvnw -pl recon-service test -Dtest=ClassifierEval -Dollama=true`) builds one
broken day (4,000 payments, seed 2031) with bank-sim, runs the real import and recon, then picks 40 breaks for each
true cause (200 in total). Each one goes to the rules and to the model. bank-sim's truth file is the answer key.

| Classifier | Right | Accuracy | Time per break |
|---|---|---|---|
| Rules (`RulesClassifier`) | 196 / 200 | **98.0%** | ~0 ms |
| AI (qwen2.5:3b, CPU, temperature 0) | 157 / 200 | **78.5%** | 7.8 s |
| Human (50 of the same breaks; 10 labelled by me, 40 read from the facts) | 50 / 50 | 100% | — |

On those 50 breaks: rules 50/50, AI 40/50.

## Where they go wrong (`report.txt` has both confusion matrices)
- **The AI never answers UNKNOWN.** It said TIMING for 36 of the 40 UNKNOWN breaks, with confidence 1.00. Its
  explanation even says "posted after the cut-off" when the facts say "posted at 14:02, before the cut-off", and the
  prompt says in capitals that this is not TIMING. Its confidence tells you nothing about whether it's right.
- **The 4 rule mistakes can't be fixed from the data.** The bank lost a *refund*. That leaves exactly the same
  facts as a refund the bank hasn't processed yet (a REFUND in our books, nothing at the bank). Only asking the
  bank can tell them apart.

## What we did with it
The break page shows the **rules' answer first**, with an **"Ask AI (second opinion)"** button and a **warning when
the two disagree** (`GET /breaks/{id}/suggestion?by=rules|ai`). Nothing is saved, and a person still proposes and
approves every adjustment.

Files: `report.txt` (scores and confusion matrices), `results.csv` (all 200 breaks, with the AI's explanations),
`hand-labels.txt` (the 50 breaks as a person sees them), `hand-label-results.csv` (human vs rules vs AI vs truth).
