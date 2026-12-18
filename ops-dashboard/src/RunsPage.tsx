import { useMutation } from '@tanstack/react-query'
import { useState, type FormEvent } from 'react'
import { useNavigate } from 'react-router'
import { startRun } from './api'
import { hasRole, useSession } from './session'

/** Start a recon run for a date range, then go to its summary. */
export default function RunsPage() {
  const session = useSession()
  const navigate = useNavigate()
  const [from, setFrom] = useState('')
  const [to, setTo] = useState('')
  const [openId, setOpenId] = useState('')

  // useMutation: for calls that CHANGE something (POST). It tracks "running" and "failed" for us.
  const run = useMutation({
    mutationFn: () => startRun(session, from, to),
    onSuccess: (summary) => navigate(`/runs/${summary.id}`),
  })

  function submit(event: FormEvent) {
    event.preventDefault()
    run.mutate()
  }

  // The server enforces this anyway (403); hiding the form just doesn't offer a button that can't work.
  const canRun = hasRole(session, 'OPS_MAKER', 'ADMIN')

  return (
    <div className="stack">
      <h2>Recon runs</h2>
      {canRun ? (
        <form className="card row" onSubmit={submit}>
          <label>
            From
            <input type="date" value={from} onChange={(e) => setFrom(e.target.value)} />
          </label>
          <label>
            To
            <input type="date" value={to} onChange={(e) => setTo(e.target.value)} />
          </label>
          <button type="submit" disabled={run.isPending || !from || !to || to < from}>
            {run.isPending ? 'Running…' : 'Run recon'}
          </button>
          {run.isError && <p className="error">{run.error.message}</p>}
        </form>
      ) : (
        <p className="muted">Only makers and admins start runs. You can open an existing one.</p>
      )}
      <form className="card row" onSubmit={(e) => { e.preventDefault(); navigate(`/runs/${openId}`) }}>
        <label>
          Open run #
          <input value={openId} onChange={(e) => setOpenId(e.target.value.replace(/\D/g, ''))} />
        </label>
        <button type="submit" disabled={!openId}>Open</button>
      </form>
    </div>
  )
}
