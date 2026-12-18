import { useQuery } from '@tanstack/react-query'
import { useParams } from 'react-router'
import { getRunSummary, rupees } from './api'
import { useSession } from './session'

const OUTCOME_LABELS: Record<string, string> = {
  MATCHED: 'Matched',
  UNMATCHED_INTERNAL: 'Ours only (bank never paid)',
  UNMATCHED_BANK: 'Bank only (not in our books)',
  DUPLICATE: 'Duplicate bank lines',
}

/** One run's result: the match rate, which rule matched what, and what's left for a human. */
export default function RunSummaryPage() {
  const session = useSession()
  const { id } = ____1____()          // the :id from the URL /runs/:id, like @PathVariable

  // useQuery: for calls that READ. It fetches, caches under the key, and tracks loading / error.
  const summary = ____2____({
    queryKey: ['run', ____3____],
    queryFn: () => getRunSummary(session, id!),
  })

  if (summary.____4____) {
    return <p>Loading run {id}…</p>
  }
  if (summary.isError) {
    return <p className="error">Couldn't load run {id}: {summary.error.message}</p>
  }

  const run = summary.____5____
  return (
    <div className="stack">
      <h2>
        Run #{run.id} <span className="muted">{run.from === run.to ? run.from : `${run.from} → ${run.to}`}</span>
        <span className="badge">{run.status}</span>
      </h2>

      <div className="tiles">
        <Tile label="Match rate" value={`${run.matchRatePercent}%`} />
        <Tile label="Our transactions" value={run.internalCount.toLocaleString('en-IN')} />
        <Tile label="Bank lines" value={run.bankCount.toLocaleString('en-IN')} />
      </div>

      <section className="card">
        <h3>Matched, by rule</h3>
        <table>
          <thead>
            <tr><th>Rule</th><th className="num">Count</th><th className="num">Amount</th><th className="num">% of ours</th></tr>
          </thead>
          <tbody>
            {Object.entries(run.matchedByRule).map(([rule, total]) => (
              <tr key={rule}>
                <td>{rule}</td>
                <td className="num">{total.count}</td>
                <td className="num">{rupees(total.amount)}</td>
                <td className="num">{total.percentOfInternal}%</td>
              </tr>
            ))}
          </tbody>
        </table>
      </section>

      <section className="card">
        <h3>Outcomes</h3>
        <table>
          <thead>
            <tr><th>Outcome</th><th className="num">Count</th><th className="num">Amount</th></tr>
          </thead>
          <tbody>
            {Object.entries(OUTCOME_LABELS).map(([outcome, label]) => (
              <tr key={outcome}>
                <td>{label}</td>
                <td className="num">{run.outcomes[outcome]?.count ?? 0}</td>
                <td className="num">{rupees(run.outcomes[outcome]?.amount ?? 0)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </section>
    </div>
  )
}

function Tile({ label, value }: { label: string; value: string }) {
  return (
    <div className="card tile">
      <span className="muted">{label}</span>
      <strong>{value}</strong>
    </div>
  )
}
