// Everything that talks to recon-service lives here, like a RestClient wrapper in Spring.

export type Session = {
  token: string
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
function readClaims(token: string): { username: string; roles: string[] } {
  const payload = token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/')
  const claims = JSON.parse(atob(payload))
  return { username: claims.username, roles: claims.roles ?? [] }
}
