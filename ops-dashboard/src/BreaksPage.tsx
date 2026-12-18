import { useQuery } from '@tanstack/react-query'
import { Link, useSearchParams } from 'react-router'
import { BREAK_KINDS, BREAK_STATUSES, listBreaks, rupees } from './api'
import { useSession } from './session'

/**
 * The break queue. The filters live in the URL (/breaks?status=OPEN&assignee=me), so a filtered view can
 * be bookmarked or sent to a colleague, and the back button restores it.
 */
export default function BreaksPage() {
  const session = useSession()
  // The URL's ?a=b&c=d part, read and written like a Map<String, String>. Like @RequestParam.
  const [params, setParams] = useSearchParams()

  const breaks = useQuery({
    queryKey: ['breaks', params.toString()],      // each filter combination is cached separately
    queryFn: () => listBreaks(session, params),
  })

  /** Changes one filter in the URL; an empty value removes it ("any"). */
  function setFilter(name: string, value: string) {
    const next = new URLSearchParams(params)      // a copy: never change the current one in place
    if (value === '') {
      next.delete(name)
    } else {
      next.set(name, value)
    }
    setParams(next)
  }

  return (
    <div className="stack">
      <h2>Breaks</h2>

      <div className="card row">
        <label>
          Status
          <select value={params.get('status') ?? ''} onChange={(e) => setFilter('status', e.target.value)}>
            <option value="">Any</option>
            {BREAK_STATUSES.map((s) => <option key={s} value={s}>{s}</option>)}
          </select>
        </label>
        <label>
          Kind
          <select value={params.get('kind') ?? ''} onChange={(e) => setFilter('kind', e.target.value)}>
            <option value="">Any</option>
            {Object.entries(BREAK_KINDS).map(([k, label]) => <option key={k} value={k}>{label}</option>)}
          </select>
        </label>
        <label>
          Assigned to
          <select value={params.get('assignee') ?? ''} onChange={(e) => setFilter('assignee', e.target.value)}>
            <option value="">Anyone</option>
            <option value="me">Me</option>
          </select>
        </label>
      </div>

      {breaks.isPending && <p>Loading breaks…</p>}
      {breaks.isError && <p className="error">Couldn't load breaks: {breaks.error.message}</p>}
      {breaks.isSuccess && (
        <section className="card">
          <p className="muted">
            {breaks.data.length === 0 ? 'No breaks match these filters.'
              : breaks.data.length === 100 ? 'Showing the first 100.' : breaks.data.length === 1 ? '1 break' : `${breaks.data.length} breaks`}
          </p>
          {breaks.data.length > 0 && (
            <table>
              <thead>
                <tr>
                  <th>#</th><th>Kind</th><th>Payment</th><th>Type</th><th className="num">Amount</th>
                  <th>Txn date</th><th>Status</th><th>Assigned to</th>
                </tr>
              </thead>
              <tbody>
                {breaks.data.map((b) => (
                  <tr key={b.id}>
                    <td><Link to={`/breaks/${b.id}`}>{b.id}</Link></td>
                    <td>{BREAK_KINDS[b.kind] ?? b.kind}</td>
                    <td className="mono">{b.paymentId ?? '—'}</td>
                    <td>{b.type}</td>
                    <td className="num">{rupees(b.amount)}</td>
                    <td>{b.txnDate}</td>
                    <td><span className={'status status-' + b.status}>{b.status}</span></td>
                    <td>{b.assigneeId === null ? '—' : b.assigneeId === session.userId ? 'Me' : `user ${b.assigneeId}`}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </section>
      )}
    </div>
  )
}
