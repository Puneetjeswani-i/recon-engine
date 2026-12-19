import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { CAUSES, suggestCause, type CauseSuggestion } from './api'
import { useSession } from './session'

/**
 * "Why did this break happen?" The rules answer straight away (instant, 98% on the exam). The AI is a second
 * opinion you ask for (about 8 s, 78.5% on the exam). If they disagree, say so loudly: a person must check.
 */
export default function SuggestionCard({ breakId }: { breakId: string }) {
  const session = useSession()
  const [askedAi, setAskedAi] = useState(false)

  // ✍️ 1: the rules answer loads with the page, like the break itself
  const rules = useQuery({
    queryKey: ['suggestion', breakId, 'rules'],
    queryFn: () => suggestCause(session, breakId, 'rules'),
  })

  const ai = useQuery({
    queryKey: ['suggestion', breakId, 'ai'],
    queryFn: () => suggestCause(session, breakId, 'ai'),
    enabled: askedAi,           // ✍️ 2: don't call the model until the button is pressed
    staleTime: Infinity,     // the facts don't change while you look: never re-ask the model by itself
    retry: false,            // a 503 means the model is down; trying again just waits another 2 minutes
  })

  // ✍️ 3: true when both have answered and they picked different causes
  const disagree = rules.isSuccess && ai.isSuccess && rules.data.category !== ai.data.category

  return (
    <section className="card stack">
      <h3>Likely cause <span className="muted">(a suggestion: you decide)</span></h3>
      {rules.isPending && <p className="muted">Checking the rules…</p>}
      {rules.isError && <p className="error">{rules.error.message}</p>}
      {rules.isSuccess && <Answer s={rules.data} />}

      {!askedAi && <div><button className="small secondary" onClick={() => setAskedAi(true)}>Ask AI (second opinion)</button></div>}
      {askedAi && ai.isPending && <p className="muted">Asking the AI… this takes a few seconds.</p>}
      {ai.isError && <p className="error">{ai.error.message}</p>}
      {ai.isSuccess && <Answer s={ai.data} />}

      {disagree && (
        <p className="warning">⚠ The rules and the AI disagree. Read the facts below and decide yourself.</p>
      )}
      {rules.isSuccess && (
        <details>
          <summary className="muted">Facts they were given</summary>
          <pre className="facts">{rules.data.facts}</pre>
        </details>
      )}
    </section>
  )
}

function Answer({ s }: { s: CauseSuggestion }) {
  return (
    <p>
      <span className="pill">{s.by === 'rules' ? 'Rules' : `AI · ${s.by}`}</span>{' '}
      <strong>{CAUSES[s.category]}</strong>{' '}
      <span className="muted">{Math.round(s.confidence * 100)}% sure</span>
      <br />
      <span className="muted">{s.explanation}</span>
    </p>
  )
}
