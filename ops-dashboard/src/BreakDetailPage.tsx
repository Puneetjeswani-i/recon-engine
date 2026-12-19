import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState, type FormEvent } from 'react'
import { Link, useParams } from 'react-router'
import {
  ADJUSTMENT_FOR_KIND, BREAK_KINDS, addComment, adjustmentsForBreak, assignBreak, getBreak, proposeAdjustment,
  rupees, when, type Break,
} from './api'
import SuggestionCard from './SuggestionCard'
import { hasRole, useSession } from './session'

const ACTIVE = ['OPEN', 'IN_PROGRESS', 'PENDING_APPROVAL']
const LIVE_ADJUSTMENT = ['PROPOSED', 'APPROVED']

/** One break: what's missing, who's on it, what was said and done, and (for a maker) proposing the fix. */
export default function BreakDetailPage() {
  const session = useSession()
  const { id } = useParams()
  const queryClient = useQueryClient()

  const detail = useQuery({ queryKey: ['break', id], queryFn: () => getBreak(session, id!) })
  const adjustments = useQuery({ queryKey: ['adjustments', 'break', id], queryFn: () => adjustmentsForBreak(session, id!) })

  /** After any change, throw away the cached copies, so every screen shows the server's new state. */
  function refresh() {
    queryClient.invalidateQueries({ queryKey: ['break', id] })
    queryClient.invalidateQueries({ queryKey: ['adjustments'] })
    queryClient.invalidateQueries({ queryKey: ['breaks'] })
  }

  const assign = useMutation({
    mutationFn: (assigneeId: number | null) => assignBreak(session, id!, assigneeId),
    onSuccess: refresh,
  })

  const [commentText, setCommentText] = useState('')
  const comment = useMutation({
    mutationFn: () => addComment(session, id!, commentText),
    onSuccess: () => {
      setCommentText('')
      queryClient.invalidateQueries({ queryKey: ['break', id] })
    },
  })

  const [reason, setReason] = useState('')
  const propose = useMutation({
    mutationFn: () => proposeAdjustment(session, id!, reason),
    onSuccess: () => {
      setReason('')
      refresh()
    },
  })

  if (detail.isPending) {
    return <p>Loading break {id}…</p>
  }
  if (detail.isError) {
    return <p className="error">Couldn't load break {id}: {detail.error.message}</p>
  }

  const b = detail.data.breakItem
  const active = ACTIVE.includes(b.status)
  const worksBreaks = hasRole(session, 'OPS_MAKER', 'OPS_CHECKER')
  const hasLiveAdjustment = adjustments.data?.some((a) => LIVE_ADJUSTMENT.includes(a.status)) ?? false
  const canPropose = hasRole(session, 'OPS_MAKER') && (b.status === 'OPEN' || b.status === 'IN_PROGRESS') && !hasLiveAdjustment

  return (
    <div className="stack">
      <p><Link to="/breaks">← All breaks</Link></p>
      <h2>
        Break #{b.id} <span className="muted">{BREAK_KINDS[b.kind] ?? b.kind} · {rupees(b.amount)}</span>
        <span className={'status status-' + b.status}>{b.status}</span>
      </h2>

      <div className="sides">
        <Side title="Our books" item={b} present={b.entryId !== null} id={b.entryId && `ledger entry #${b.entryId}`}
              missing="Not in our books." />
        <Side title="Bank statement" item={b} present={b.settlementLineId !== null}
              id={b.settlementLineId && `settlement line #${b.settlementLineId}`}
              missing={b.kind === 'DUPLICATE' ? '' : 'No bank line found for this payment.'} />
      </div>
      {b.kind === 'DUPLICATE' && (
        <p className="muted">This bank line repeats one that already matched our transaction: the bank paid it twice.</p>
      )}

      {active && <SuggestionCard breakId={id!} />}

      <section className="card stack">
        <h3>Work</h3>
        <p>
          Assigned to: <strong>{b.assigneeId === null ? 'nobody' : b.assigneeId === session.userId ? 'me' : `user ${b.assigneeId}`}</strong>
          {active && worksBreaks && b.assigneeId !== session.userId && (
            <button className="small" disabled={assign.isPending} onClick={() => assign.mutate(session.userId)}>Assign to me</button>
          )}
          {active && worksBreaks && b.assigneeId === session.userId && (
            <button className="small secondary" disabled={assign.isPending} onClick={() => assign.mutate(null)}>Unassign</button>
          )}
        </p>
        {assign.isError && <p className="error">{assign.error.message}</p>}

        {canPropose && (
          <form className="stack" onSubmit={(e: FormEvent) => { e.preventDefault(); propose.mutate() }}>
            <strong>Propose an adjustment</strong>
            <span className="muted">{ADJUSTMENT_FOR_KIND[b.kind]}. A checker must approve it before anything posts.</span>
            <textarea placeholder="Why? e.g. bank confirmed it will not pay" value={reason}
                      onChange={(e) => setReason(e.target.value)} rows={2} />
            <div><button type="submit" disabled={propose.isPending || !reason.trim()}>Propose {rupees(b.amount)}</button></div>
            {propose.isError && <p className="error">{propose.error.message}</p>}
          </form>
        )}
      </section>

      {adjustments.isSuccess && adjustments.data.length > 0 && (
        <section className="card">
          <h3>Adjustments</h3>
          <table>
            <thead>
              <tr><th>#</th><th>Type</th><th className="num">Amount</th><th>Status</th><th>Reason</th><th>Decision</th></tr>
            </thead>
            <tbody>
              {adjustments.data.map((a) => (
                <tr key={a.id}>
                  <td>{a.id}</td>
                  <td>{a.type}</td>
                  <td className="num">{rupees(a.amount)}</td>
                  <td><span className={'status status-' + a.status}>{a.status}</span></td>
                  <td>{a.reason}</td>
                  <td>{a.decisionNote ?? '—'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </section>
      )}

      <section className="card stack">
        <h3>Comments</h3>
        {detail.data.comments.length === 0 && <p className="muted">No comments yet.</p>}
        {detail.data.comments.map((c) => (
          <div key={c.id} className="comment">
            <span className="muted">{c.author} · {when(c.createdAt)}</span>
            <p>{c.body}</p>
          </div>
        ))}
        {worksBreaks && (
          <form className="row" onSubmit={(e: FormEvent) => { e.preventDefault(); comment.mutate() }}>
            <input className="grow" placeholder="Add a comment" value={commentText}
                   onChange={(e) => setCommentText(e.target.value)} />
            <button type="submit" disabled={comment.isPending || !commentText.trim()}>Comment</button>
          </form>
        )}
        {comment.isError && <p className="error">{comment.error.message}</p>}
      </section>

      <section className="card">
        <h3>History</h3>
        <table>
          <tbody>
            {detail.data.history.map((h) => (
              <tr key={h.id}>
                <td className="muted nowrap">{when(h.at)}</td>
                <td>{h.actor}</td>
                <td className="mono">{h.action}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </section>
    </div>
  )
}

/** One side of the comparison: the item's facts if it's on this side, or why it isn't. */
function Side({ title, item, present, id, missing }: {
  title: string
  item: Break
  present: boolean
  id: string | null | 0
  missing: string
}) {
  return (
    <section className={'card side ' + (present ? '' : 'side-missing')}>
      <h3>{title}</h3>
      {present ? (
        <dl>
          <dt>Payment</dt><dd className="mono">{item.paymentId ?? 'reference unreadable'}</dd>
          <dt>Type</dt><dd>{item.type}</dd>
          <dt>Amount</dt><dd>{rupees(item.amount)}</dd>
          <dt>Date</dt><dd>{item.txnDate}</dd>
          <dt>Record</dt><dd className="muted">{id}</dd>
        </dl>
      ) : (
        <p className="muted">{missing}</p>
      )}
    </section>
  )
}
