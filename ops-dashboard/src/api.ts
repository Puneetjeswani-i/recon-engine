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
