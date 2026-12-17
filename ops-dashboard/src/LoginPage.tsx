import { useState, type FormEvent } from 'react'
import { login, type Session } from './api'

type Props = {
  onLoggedIn: (session: Session) => void
}

/** The login form. On success it hands the session up to App; it doesn't keep the token itself. */
export default function LoginPage({ onLoggedIn }: Props) {
  const [username, setUsername] = useState('')
  const [password, setPassword] = useState('')
  const [error, setError] = ____1____<string | null>(null)
  const [busy, setBusy] = useState(false)

  async function submit(event: FormEvent) {
    event.____2____()          // a form would otherwise reload the whole page
    setBusy(true)
    setError(null)
    try {
      const session = ____3____ login(username, password)
      onLoggedIn(____4____)
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Login failed')
    } finally {
      setBusy(false)
    }
  }

  return (
    <form className="card login" onSubmit={submit}>
      <h1>Recon Ops</h1>
      <label>
        Username
        <input value={username} onChange={(e) => ____5____(e.target.value)} autoFocus />
      </label>
      <label>
        Password
        <input type="password" value={password} onChange={(e) => setPassword(e.target.value)} />
      </label>
      {error && <p className="error">{error}</p>}
      <button type="submit" disabled={busy || !username || !password}>
        {busy ? 'Signing in…' : 'Sign in'}
      </button>
    </form>
  )
}
