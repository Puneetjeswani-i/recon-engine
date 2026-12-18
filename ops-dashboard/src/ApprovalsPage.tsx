import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link } from 'react-router'
import { decideAdjustment, listAdjustments, rupees, when, type Adjustment } from './api'
import { hasRole, useSession } from './session'

/** The checker's queue: adjustments makers have proposed, waiting for a second person to decide. */
export default function ApprovalsPage() {
  const session = useSession()
  const proposed = useQuery({
    queryKey: ['adjustments', 'PROPOSED'],
    queryFn: () => listAdjustments(session, 'PROPOSED'),
  })

  return (
    <div className="stack">
      <h2>Approvals</h2>
      <p className="muted">
        Each adjustment moves money once approved. A different person from the one who proposed it must decide.
      </p>
      {proposed.isPending && <p>Loading…</p>}
      {proposed.isError && <p className="error">Couldn't load: {proposed.error.message}</p>}
      {proposed.isSuccess && proposed.data.length === 0 && <p className="card muted">Nothing waiting for approval.</p>}
      {proposed.isSuccess && proposed.data.map((a) => <Proposal key={a.id} adjustment={a} />)}
    </div>
  )
}

/** One proposal with its own note box and buttons, so deciding one doesn't disturb the others. */
function Proposal({ adjustment: a }: { adjustment: Adjustment }) {
  const session = useSession()
  const queryClient = useQueryClient()
  const [note, setNote] = useState('')

  const decide = useMutation({
    mutationFn: (action: 'approve' | 'reject') => decideAdjustment(session, a.id, action, note),
    onSuccess: () => {
      // The adjustment, its break and the break lists all changed: evict them all.
      queryClient.invalidateQueries({ queryKey: [____4____] })
      queryClient.invalidateQueries({ queryKey: ['break'] })
      queryClient.invalidateQueries({ queryKey: ['breaks'] })
    },
  })

  const isChecker = hasRole(session, 'OPS_CHECKER')
  // Your own proposal: the buttons would only earn a 403 from the server, so say why instead.
  const isMine = a.makerId ____1____ session.userId

  return (
    <section className="card stack">
      <div className="row spread">
        <strong>
          #{a.id} · {a.type} · {rupees(a.amount)}
        </strong>
        <Link to={`/breaks/${a.breakId}`}>Break #{a.breakId}</Link>
      </div>
      <p>“{a.reason}”</p>
      <p className="muted">Proposed by {isMine ? 'you' : `user ${a.makerId}`} · {when(a.createdAt)}</p>

      {isChecker && isMine && <p className="warning">You proposed this, so someone else must approve or reject it.</p>}
      {isChecker && ____2____ && (
        <div className="row">
          <input className="grow" placeholder="Note (required to reject)" value={note}
                 onChange={(e) => setNote(e.target.value)} />
          <button disabled={decide.isPending} onClick={() => decide.mutate(____3____)}>Approve</button>
          <button className="danger" disabled={decide.isPending || note.trim() === ''}
                  onClick={() => decide.mutate('reject')}>Reject</button>
        </div>
      )}
      {decide.isError && <p className="error">{decide.error.message}</p>}
    </section>
  )
}
