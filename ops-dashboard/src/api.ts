// Everything that talks to recon-service lives here, like a RestClient wrapper in Spring.

export type Session = {
  token: string
  userId: number
  username: string
  roles: string[]
}

/** Thrown for any non-2xx answer, carrying the HTTP status so screens can react to 401 / 403 / 409. */
export class ApiError extends Error {
  status: number

  constructor(status: number, message: string) {
    super(message)
    this.status = status
  }
}

/** POST /auth/login. Returns the session, or throws ApiError(401) for wrong username or password. */
export async function login(username: string, password: string): Promise<Session> {
  const response = await fetch('/api/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password }),
  })
  if (!response.ok) {
    throw new ApiError(response.status, response.status === 401 ? 'Wrong username or password' : 'Login failed')
  }
  const body: { accessToken: string } = await response.json()
  return { token: body.accessToken, ...readClaims(body.accessToken) }
}

/**
 * Reads the username and roles out of the token, only to SHOW them (which buttons to display).
 * The browser can't check the signature and doesn't need to: the server checks it on every call.
 */
function readClaims(token: string): { userId: number; username: string; roles: string[] } {
  const payload = token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/')
  const claims = JSON.parse(atob(payload))
  return { userId: Number(claims.sub), username: claims.username, roles: claims.roles ?? [] }
}

/**
 * Any call to recon with the user's token. Non-2xx becomes ApiError with the server's message
 * (Spring's ProblemDetail puts it in "detail"), so screens can show why: 403, 404, 409...
 */
export async function apiFetch<T>(session: Session, path: string, init: RequestInit = {}): Promise<T> {
  const response = await fetch('/api' + path, {
    ...init,
    headers: {
      'Content-Type': 'application/json',
      Authorization: 'Bearer ' + session.token,
      ...init.headers,
    },
  })
  if (!response.ok) {
    const problem = await response.json().catch(() => null)
    throw new ApiError(response.status, problem?.detail ?? `${response.status} ${response.statusText}`)
  }
  return response.status === 204 ? (undefined as T) : response.json()
}

// --- recon runs: the same shapes as ReconRunController's records

export type OutcomeTotal = { count: number; amount: number }
export type RuleTotal = { count: number; amount: number; percentOfInternal: number }

export type RunSummary = {
  id: number
  from: string
  to: string
  status: string
  internalCount: number
  bankCount: number
  outcomes: Record<string, OutcomeTotal>
  matchRatePercent: number
  matchedByRule: Record<string, RuleTotal>
}

export function startRun(session: Session, from: string, to: string): Promise<RunSummary> {
  return apiFetch(session, '/recon-runs', { method: 'POST', body: JSON.stringify({ from, to }) })
}

export function getRunSummary(session: Session, id: string): Promise<RunSummary> {
  return apiFetch(session, `/recon-runs/${id}/summary`)
}

/** Paise to rupees for display: 123456 → "₹1,234.56". Money stays a whole number of paise until here. */
export function rupees(paise: number): string {
  return new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' }).format(paise / 100)
}

// --- breaks: the same shape as BreakService.Break

export type Break = {
  id: number
  kind: string
  entryId: number | null
  settlementLineId: number | null
  paymentId: string | null
  type: string
  amount: number
  txnDate: string
  status: string
  assigneeId: number | null
  openedByRun: number
  lastSeenRun: number
  resolvedByRun: number | null
  openedAt: string
  updatedAt: string
}

export const BREAK_KINDS: Record<string, string> = {
  UNMATCHED_INTERNAL: 'Ours only',
  UNMATCHED_BANK: 'Bank only',
  DUPLICATE: 'Duplicate',
}

export const BREAK_STATUSES = ['OPEN', 'IN_PROGRESS', 'PENDING_APPROVAL', 'RESOLVED', 'AUTO_RESOLVED']

/** GET /breaks with the filters as they are in the page's URL (status, kind, assignee). */
export function listBreaks(session: Session, filters: URLSearchParams): Promise<Break[]> {
  const query = filters.toString()
  return apiFetch(session, '/breaks' + (query ? '?' + query : ''))
}

export type Comment = { id: number; authorId: number; author: string; body: string; createdAt: string }

export type AuditEntry = {
  id: number
  at: string
  actorId: number | null
  actor: string
  action: string
  entity: string
  entityId: number
  details: string | null
}

export type BreakDetail = { breakItem: Break; comments: Comment[]; history: AuditEntry[] }

export function getBreak(session: Session, id: string): Promise<BreakDetail> {
  return apiFetch(session, `/breaks/${id}`)
}

/** Assigns to a user. There is no unassign: the backend reads a missing id as "the caller takes it". */
export function assignBreak(session: Session, id: string, assigneeId: number): Promise<Break> {
  return apiFetch(session, `/breaks/${id}/assign`, { method: 'POST', body: JSON.stringify({ assigneeId }) })
}

export function addComment(session: Session, id: string, body: string): Promise<Comment> {
  return apiFetch(session, `/breaks/${id}/comments`, { method: 'POST', body: JSON.stringify({ body }) })
}

// --- adjustments: the same shape as the Adjustment record

export type Adjustment = {
  id: number
  breakId: number
  type: string
  amount: number
  currency: string
  reason: string
  status: string
  makerId: number
  checkerId: number | null
  decisionNote: string | null
  ledgerEntryId: number | null
  createdAt: string
  decidedAt: string | null
  postedAt: string | null
}

/** What fixing each kind of break does to the books. The server picks the type; this only explains it. */
export const ADJUSTMENT_FOR_KIND: Record<string, string> = {
  UNMATCHED_INTERNAL: 'WRITE_OFF: the bank will never pay this, so book it as a loss',
  UNMATCHED_BANK: 'SUSPENSE: park the money we received until someone finds what it is for',
  DUPLICATE: 'REFUND_TO_BANK: the bank paid twice; record that we owe the extra back',
}

export function adjustmentsForBreak(session: Session, breakId: string): Promise<Adjustment[]> {
  return apiFetch(session, `/adjustments?breakId=${breakId}`)
}

export function proposeAdjustment(session: Session, breakId: string, reason: string): Promise<Adjustment> {
  return apiFetch(session, `/breaks/${breakId}/adjustments`, { method: 'POST', body: JSON.stringify({ reason }) })
}

/** "2026-12-17T17:19:47.085Z" → "17 Dec 2026, 22:49" in the user's own time zone. */
export function when(instant: string): string {
  return new Date(instant).toLocaleString('en-IN', { dateStyle: 'medium', timeStyle: 'short' })
}

export function listAdjustments(session: Session, status: string): Promise<Adjustment[]> {
  return apiFetch(session, `/adjustments?status=${status}`)
}

/** Approve (note optional) or reject (note required). The server enforces four-eyes: never your own. */
export function decideAdjustment(session: Session, id: number, action: 'approve' | 'reject', note: string): Promise<Adjustment> {
  return apiFetch(session, `/adjustments/${id}/${action}`, { method: 'POST', body: JSON.stringify({ note }) })
}

export type BreakCategory = 'MDR_DEDUCTION' | 'REFUND_PENDING' | 'DUPLICATE' | 'TIMING' | 'UNKNOWN'

/** A classifier's guess at why a break happened. Only a suggestion: nothing is saved. */
export type CauseSuggestion = {
  by: string                // "rules" or the model's name
  category: BreakCategory
  confidence: number        // 0..1
  explanation: string
  facts: string             // exactly what the classifier was given
}

export function suggestCause(session: Session, breakId: string, by: 'rules' | 'ai'): Promise<CauseSuggestion> {
  return apiFetch(session, `/breaks/${breakId}/suggestion?by=${by}`)
}

export const CAUSES: Record<BreakCategory, string> = {
  MDR_DEDUCTION: 'Bank fee taken off (MDR)',
  REFUND_PENDING: 'Refund not processed by the bank yet',
  DUPLICATE: 'Bank sent the same line twice',
  TIMING: "In the bank's next file (after cut-off)",
  UNKNOWN: 'Unknown: needs a person',
}
